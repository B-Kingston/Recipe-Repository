Test-only TLS fixtures for `pkg/https/live_tests.blood`. `ca.pem` is a throwaway test CA; all
keys in this directory are public test material and must never be trusted or reused.
`https_test_server.py` binds only to 127.0.0.1 and serves HTTP/TLS test endpoints.
