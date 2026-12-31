#!/usr/bin/env python3
"""시험용: 지금의 OTP 코드를 출력한다 (Google Authenticator와 같은 값).

실제로는 부모 폰의 OTP 앱을 쓰면 됩니다. 이 도구는 폰 없이 시험할 때만 씁니다.

usage: kg_totp.py <Base32 비밀키> [유닉스시각]
"""
import base64
import hashlib
import hmac
import struct
import sys
import time


def totp(secret_b32: str, at: float, digits: int = 6, step: int = 30) -> str:
    key = base64.b32decode(secret_b32.upper() + "=" * (-len(secret_b32) % 8))
    h = hmac.new(key, struct.pack(">Q", int(at) // step), hashlib.sha1).digest()
    off = h[-1] & 0x0F
    code = struct.unpack(">I", h[off:off + 4])[0] & 0x7FFFFFFF
    return str(code % 10 ** digits).zfill(digits)


if __name__ == "__main__":
    if len(sys.argv) not in (2, 3):
        sys.exit(__doc__)
    print(totp(sys.argv[1], float(sys.argv[2]) if len(sys.argv) == 3 else time.time()))
