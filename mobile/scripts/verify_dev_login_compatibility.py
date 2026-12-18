"""Check the live API contract before signing DEV mobile releases."""

import json
import sys


def supports_approved_login(payload):
    """Require explicit support for both sign-in paths on the deployed API."""
    return (
        isinstance(payload, dict)
        and type(payload.get("apiVersion")) is int
        and payload["apiVersion"] == 1
        and payload.get("staffApprovedLogin") is True
        and payload.get("riderApprovedLogin") is True
    )


if __name__ == "__main__":
    try:
        ready = supports_approved_login(json.load(sys.stdin))
    except (ValueError, UnicodeError):
        ready = False
    if not ready:
        sys.exit("DEV release blocked. Deploy the compatible backend and enable both approved login flows before rerunning this workflow.")
    print("DEV API supports approved Staff and Rider sign-in.")
