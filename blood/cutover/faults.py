#!/usr/bin/env python3
"""Break the switch at every step, in a rehearsal project, and check the return.

  faults.py --project LAB --compose-dir DIR --state-dir DIR --image NEW [--only TEXT]

The project must be running the old app on a COPY of the data. After every case
the old image must serve and the database must be identical to the start.
Cases that need a small disk run only if the data volume is under 1 GB (a
tmpfs volume held by a container named LAB-hold).
"""
import argparse
import glob
import os
import signal
import subprocess
import sys
import tempfile
import time

import cutover
import fingerprint

PHASES = ("before-stop", "stopped", "saved", "kept", "closed", "closed-stopped", "opening")
SQL = {
    "title changed": "UPDATE recipes SET title=title||'x' WHERE id=(SELECT min(id) FROM recipes)",
    "photo changed": "UPDATE recipes SET thumbnail_jpeg=thumbnail_jpeg||x'00' WHERE id=(SELECT min(id) FROM recipes WHERE thumbnail_jpeg IS NOT NULL)",
    "ingredient lost": "DELETE FROM recipe_step_ingredients WHERE id=(SELECT min(id) FROM recipe_step_ingredients)",
    "chat text changed": "UPDATE recipe_chat_messages SET content='' WHERE id=(SELECT min(id) FROM recipe_chat_messages)",
    "note lost": "DELETE FROM recipe_notes WHERE id=(SELECT min(id) FROM recipe_notes)",
    "version lost": "DELETE FROM recipe_versions WHERE id=(SELECT min(id) FROM recipe_versions)",
    "recipe lost": "DELETE FROM recipes WHERE id=(SELECT min(id) FROM recipes)",
    "setting changed": "UPDATE app_settings SET value='x' WHERE rowid=(SELECT min(rowid) FROM app_settings)",
    "login changed": "UPDATE pi_credentials SET credential_json='{}' WHERE rowid=(SELECT min(rowid) FROM pi_credentials)",
}


class Suite:
    def __init__(self, a):
        self.a = a
        self.volume = f"{a.project}_recipe-data"
        self.closed = f"{a.project}-cutover-closed"
        self.app = f"{a.project}-recipes-1"
        self.old = self.running()
        self.bad = []

    def running(self):
        return subprocess.run(["docker", "inspect", "-f", "{{.Image}}", self.app],
                              capture_output=True, text=True).stdout.strip()

    def shell(self, code, *args):
        """Python in the volume, as the app's user."""
        return ("docker run --rm --log-driver none --network none --user 10001 "
                f"-v {self.volume}:/data --entrypoint python3 {self.old} -I -c \"{code}\" " + " ".join(args))

    def sql(self, statement):
        return self.shell("import sqlite3; d=sqlite3.connect('/data/recipes.sqlite3',timeout=9); "
                          f"d.execute(\\\"{statement}\\\"); d.commit()")

    def state(self):
        helper = cutover.Cutover(argparse.Namespace(project=self.a.project, state_dir=self.a.state_dir))
        path = f"{helper.dir}/faults.sqlite3"
        helper.snapshot(self.old, self.volume, "live", path)
        fp = helper.take(path)
        helper.discard(path)
        return fp

    def tool(self, command, *args, limit=300):
        return subprocess.run(
            [sys.executable, "-B", f"{cutover.HERE}/cutover.py", command, "--project", self.a.project,
             "--compose-dir", self.a.compose_dir, "--state-dir", self.a.state_dir, *args],
            capture_output=True, text=True, timeout=limit)

    def case(self, name, actions, want, image=None, then=None, kill_parent=False):
        """actions: {phase: shell command}; $P is the worker, $PP its supervisor."""
        if self.a.only and self.a.only not in name:
            return
        with tempfile.NamedTemporaryFile("w", suffix=".sh", delete=False) as f:
            f.write("#!/bin/bash\nP=$2; PP=$(ps -o ppid= -p $P | tr -d ' ')\ncase $1 in\n")
            for phase, command in actions.items():
                f.write(f"{phase}) {command} ;;\n")
            f.write("esac\n")
        os.chmod(f.name, 0o755)
        for path in glob.glob(f"{self.a.state_dir}/*-*fault*"):
            os.unlink(path)
        subprocess.run(self.shell("import glob,os; [os.unlink(p) for p in glob.glob('/data/recipes.sqlite3.*[0-9]')]"), shell=True)
        start = time.monotonic()
        r = self.tool("switch", "--step", "fault", "--image", image or self.a.image, "--really", "--skip-trial",
                      "--hook", f.name, "--health-timeout", "10", "--stop-timeout", "2", "--min-free-gb", "0")
        output, code = r.stdout + r.stderr, r.returncode
        if then:
            subprocess.run(then, shell=True, capture_output=True)
        if kill_parent or code == 3:
            r = self.tool("recover", "--health-timeout", "20", "--stop-timeout", "2")
            output += "--- recover\n" + r.stdout + r.stderr
            code = f"{code}, recover {r.returncode}"
        if code == 0:
            r = self.tool("back", "--step", "fault", "--really", "--skip-trial", "--hook", "/bin/true",
                          "--stop-timeout", "2", "--min-free-gb", "0")
            output += "--- back\n" + r.stdout + r.stderr
            code = f"0, back {r.returncode}"
        os.unlink(f.name)
        problems = [] if str(code) == str(want) else [f"exit {code}, wanted {want}"]
        try:
            if self.running() != self.old:
                problems.append("the old image does not run")
            found = [x for x in fingerprint.compare(self.start, self.state()) if not x[0]]
            problems += [" ".join(map(str, x[1:])) for x in found[:5]]
        except Exception as e:  # noqa: BLE001 - any failure is a failed case
            problems.append(f"no state: {e}")
        if glob.glob(f"{self.a.state_dir}/journal.json"):
            problems.append("journal left open")
        print(f"{'ok  ' if not problems else 'FAIL'} {name}: exit {code}, {time.monotonic() - start:.0f} s", flush=True)
        if problems or self.a.verbose:
            self.bad += [name] if problems else []
            print("     " + "\n     ".join(problems + output.splitlines()[-25:]), flush=True)

    def run(self):
        self.start = self.state()
        kill = "kill -KILL $P; sleep 0.5"
        for phase in PHASES:
            self.case(f"worker killed at {phase}", {phase: kill}, 2)
        # Killed while compose opens the compared app: compose finishes, the app stays.
        for phase, wait, want in (("kept", 0.3, 2), ("kept", 0.7, 2), ("stopped", 0.4, 2),
                                  ("opening", 0.4, "0, back 0")):
            self.case(f"killed {wait} s after {phase}, a docker command running",
                      {phase: f"(sleep {wait}; kill -KILL $P) >/dev/null 2>&1 &"}, want)
        for phase in ("opened", "healthy"):  # open and sound: it stays, then the way back
            self.case(f"worker killed at {phase}", {phase: kill}, "0, back 0")
        for phase in ("stopped", "closed"):
            self.case(f"terminated at {phase}", {phase: "kill -TERM $P; sleep 0.5"}, 2)
        for phase in ("stopped", "kept", "closed", "closed-stopped"):
            self.case(f"worker and supervisor killed at {phase}", {phase: "kill -KILL $PP $P"},
                      "-9, recover 2", kill_parent=True)
        for name, statement in SQL.items():
            self.case(f"data: {name}", {"closed": self.sql(statement)}, 2)
        broken = "FROM " + self.a.image + "\nCMD "
        for name, cmd in (("crashes", '["false"]'), ("never answers", '["sleep","600"]')):
            tag = f"{self.a.project}-fault:{name.split()[0]}"
            subprocess.run(["docker", "build", "-q", "-t", tag, "-"], input=(broken + cmd).encode(),
                           check=True, capture_output=True)
            self.case(f"new app {name}", {}, 2, image=tag)
            subprocess.run(["docker", "rmi", tag], capture_output=True)
        self.case("new app hangs after opening", {"opened": f"docker pause {self.app}"}, 2)
        block = f"{self.a.project}-block"
        self.case("port taken while offline", {"opening": f"docker run -d --rm --name {block} --network none "
                  f"--entrypoint sleep {self.old} 100; docker rm -f {self.app}; docker network ls >/dev/null; "
                  f"docker run -d --rm --name {block}-port -p {self.a.port}:3000 --entrypoint sleep {self.old} 100"},
                  "3, recover 2", then=f"docker rm -f {block} {block}-port")
        final = f"{os.path.abspath(self.a.state_dir)}/*-fault-final.sqlite3"
        spoil = f"f=$(ls -t {final} | head -1); printf XXXX | dd of=$f bs=1 seek=9000 conv=notrunc 2>/dev/null"
        self.case("outside backup damaged before use", {"saved": spoil}, 2)
        self.case("outside backup damaged, then a fault", {"closed": spoil + "; " + kill}, 2)
        hurt = self.shell("import glob,os; p=max(glob.glob('/data/recipes.sqlite3.before-fault*'),key=os.path.getmtime); "
                          "f=open(p,'r+b'); f.seek(9000); f.write(b'XXXX')")
        self.case("copy in the volume damaged, then a fault", {"closed": hurt + "; " + kill}, 2)
        ruin = self.shell("f=open('/data/recipes.sqlite3','r+b'); f.seek(4096*50); f.write(b'X'*40960)")
        self.case("database damaged by the new app", {"closed-stopped": ruin}, 2)
        self.case("backup disk full", {"stopped": "prlimit --pid $P --fsize=2000000:2000000"}, 2)
        self.case("backup disk full after the switch", {"closed-stopped": "prlimit --pid $P --fsize=2000000:unlimited"},
                  "3, recover 2")
        if self.small():
            fill = self.shell("import os; f=open('/data/fill','wb')\ntry:\n while 1: f.write(bytes(65536)); f.flush()"
                              "\nexcept OSError: os._exit(0)")
            empty = self.shell("import os; os.unlink('/data/fill')")
            for phase in ("stopped", "saved", "kept", "closed"):
                self.case(f"volume full at {phase}", {phase: fill}, 2, then=empty)
        print(f"{len(self.bad)} failed: {self.bad}")
        return 1 if self.bad else 0

    def small(self):
        r = subprocess.run(["docker", "exec", self.app, "df", "--output=size", "/data"], capture_output=True, text=True)
        return int(r.stdout.split()[-1]) < 1 << 20


if __name__ == "__main__":
    signal.signal(signal.SIGPIPE, signal.SIG_DFL)
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    for name in ("project", "compose-dir", "state-dir", "image"):
        p.add_argument("--" + name, required=True)
    p.add_argument("--port", default="127.0.0.1:3671")
    p.add_argument("--only")
    p.add_argument("--verbose", action="store_true")
    args = p.parse_args()
    if args.project == cutover.LIVE:
        p.error("never on the live project")
    sys.exit(Suite(args).run())
