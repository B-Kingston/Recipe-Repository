# server_demo

A small app on `pkg/web`: `main.blood` starts the server as the real `main` will, `notes.blood` is
the example feature the `pkg/web` README quotes, and `gate.blood` stands in for accounts and
templates. `probe.blood` has one route per server behaviour for `proof.py`.

```sh
tools/bd sh -c 'ulimit -n 8192; blood build server_demo.main -o pkg/server_demo/demo && python3 pkg/server_demo/proof.py'
```
