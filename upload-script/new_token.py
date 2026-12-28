#!/usr/bin/env python3
# Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
"""Makes an upload token for a person:  python3 upload-script/new_token.py alice"""

import hashlib
import re
import secrets
import sys

if len(sys.argv) != 2 or not re.fullmatch(r"[a-z0-9_]{1,32}", sys.argv[1]):
    sys.exit("Give a name of lower case letters, digits and underscores:  new_token.py alice")

name = sys.argv[1]
token = f"{name}.{secrets.token_urlsafe(32)}"
print(f"""Add this to the script's Environment Secrets in Bunny:
  name:  UPLOAD_TOKEN_{name.upper()}
  value: {hashlib.sha256(token.encode()).hexdigest()}

Give this to {name}, in a private message. It is not kept anywhere, so make a new one if it gets lost:
  {token}""")
