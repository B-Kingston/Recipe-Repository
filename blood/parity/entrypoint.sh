#!/bin/sh
set -eu
if [ "${RR_NO_FAKE_TIME:-0}" = "1" ]; then
  unset LD_PRELOAD
fi
exec "$@"
