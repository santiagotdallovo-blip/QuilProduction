"""Servidor OAuth 2.0 / OpenID Connect LOCAL, só para testar o gateway do Quil no emulador (V5 §32).

Segue RFC 6749 (authorization code), RFC 7636 (PKCE S256 obrigatório), RFC 7009 (revogação), OIDC Core (id_token RS256,
nonce, discovery, JWKS, userinfo). Aprova sozinho a usuária de teste "Ana" (não há senha: não é um provedor real).
Rotaciona o refresh_token a cada uso. Modos de ataque (/_test/mode?m=...) geram id_tokens errados de propósito.

Uso: python servidor_oidc_teste.py [porta] [emissor]   (padrão 9400, http://10.0.2.2:9400 = o PC visto do emulador)
Requer: cryptography (pip).
"""
import base64
import hashlib
import json
import secrets
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlencode, urlparse

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding, rsa

PORT = int(sys.argv[1]) if len(sys.argv) > 1 else 9400
ISSUER = sys.argv[2] if len(sys.argv) > 2 else f"http://10.0.2.2:{PORT}"
CLIENT_ID = "quil-teste"
REDIRECTS = {"com.santiovox.quilproduction.debug:/oauth2redirect", "com.santiovox.quilproduction:/oauth2redirect"}
USER = {"sub": "user-123", "email": "ana@example.test", "name": "Ana Teste"}

KEY = rsa.generate_private_key(public_exponent=65537, key_size=2048)
ROGUE = rsa.generate_private_key(public_exponent=65537, key_size=2048)  # chave que NÃO está no JWKS
lock = threading.Lock()
codes, access, refresh = {}, {}, {}
state = {"mode": "normal", "refreshes": 0, "revoked": 0, "tokens_issued": 0, "pkce_failures": 0}


def b64u(b: bytes) -> str:
    return base64.urlsafe_b64encode(b).rstrip(b"=").decode()


def jwk():
    n = KEY.public_key().public_numbers()
    return {"kty": "RSA", "kid": "k1", "use": "sig", "alg": "RS256",
            "n": b64u(n.n.to_bytes((n.n.bit_length() + 7) // 8, "big")), "e": b64u(n.e.to_bytes(3, "big"))}


def sign(claims: dict, mode: str) -> str:
    header = {"alg": "none" if mode == "alg_none" else "RS256", "typ": "JWT", "kid": "k1"}
    signing = f"{b64u(json.dumps(header).encode())}.{b64u(json.dumps(claims).encode())}".encode()
    if mode == "alg_none":
        return signing.decode() + "."
    key = ROGUE if mode == "bad_sig" else KEY
    return signing.decode() + "." + b64u(key.sign(signing, padding.PKCS1v15(), hashes.SHA256()))


def id_token(nonce: str) -> str:
    mode = state["mode"]
    now = int(time.time())
    claims = {"iss": ISSUER, "aud": CLIENT_ID, "sub": USER["sub"], "email": USER["email"], "name": USER["name"],
              "iat": now, "exp": now + 600, "nonce": nonce}
    if mode == "wrong_nonce":
        claims["nonce"] = "outro-" + nonce
    if mode == "wrong_aud":
        claims["aud"] = "outro-cliente"
    if mode == "expired":
        claims["exp"] = now - 3600
        claims["iat"] = now - 7200
    if mode == "wrong_iss":
        claims["iss"] = "https://impostor.example"
    return sign(claims, mode)


def issue(scope: str, nonce: str | None, with_id: bool):
    a, r = secrets.token_urlsafe(32), secrets.token_urlsafe(32)
    access[a] = {"exp": time.time() + 3600, "scope": scope, "revoked": False}
    refresh[r] = {"scope": scope, "revoked": False}
    state["tokens_issued"] += 1
    out = {"access_token": a, "token_type": "Bearer", "expires_in": 3600, "refresh_token": r, "scope": scope}
    if with_id and nonce is not None:
        out["id_token"] = id_token(nonce)
    return out


class H(BaseHTTPRequestHandler):
    # como um provedor de verdade: a conexão continua aberta. Fechando a cada resposta, a rede do emulador do Android 9 perde o último byte (33 de 80, medido com nc)
    protocol_version = "HTTP/1.1"
    timeout = 30

    def log_message(self, fmt, *args):
        sys.stderr.write("[oidc] " + fmt % args + "\n")

    def send_json(self, code, obj, extra=None):
        body = json.dumps(obj).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        for k, v in (extra or {}).items():
            self.send_header(k, v)
        self.end_headers()
        self.wfile.write(body)

    def form(self):
        n = int(self.headers.get("Content-Length") or 0)
        return {k: v[0] for k, v in parse_qs(self.rfile.read(n).decode()).items()}

    def bearer(self):
        h = self.headers.get("Authorization", "")
        if not h.startswith("Bearer "):
            return None
        t = access.get(h[7:])
        if not t or t["revoked"] or t["exp"] < time.time():
            return None
        return t

    def cut(self):
        """Queda no meio da resposta: promete 1000 bytes, manda 10 e fecha."""
        self.send_response(200)
        self.send_header("Content-Length", "1000")
        self.end_headers()
        self.wfile.write(b"0123456789")
        self.close_connection = True

    def do_GET(self):
        u = urlparse(self.path)
        q = {k: v[0] for k, v in parse_qs(u.query).items()}
        with lock:
            if u.path == "/.well-known/openid-configuration":
                return self.send_json(200, {
                    "issuer": ISSUER, "authorization_endpoint": ISSUER + "/authorize", "token_endpoint": ISSUER + "/token",
                    "userinfo_endpoint": ISSUER + "/userinfo", "jwks_uri": ISSUER + "/jwks", "revocation_endpoint": ISSUER + "/revoke",
                    "response_types_supported": ["code"], "code_challenge_methods_supported": ["S256"],
                    "id_token_signing_alg_values_supported": ["RS256"], "subject_types_supported": ["public"]})
            if u.path == "/jwks":
                return self.send_json(200, {"keys": [jwk()]})
            if u.path == "/authorize":
                redirect = q.get("redirect_uri", "")
                if q.get("client_id") != CLIENT_ID or redirect not in REDIRECTS:
                    return self.send_json(400, {"error": "invalid_request", "error_description": "client_id ou redirect_uri não registrados"})
                if q.get("response_type") != "code" or q.get("code_challenge_method") != "S256" or len(q.get("code_challenge", "")) < 43:
                    loc = redirect + "?" + urlencode({"error": "invalid_request", "error_description": "PKCE S256 obrigatório", "state": q.get("state", "")})
                else:
                    code = secrets.token_urlsafe(24)
                    codes[code] = {"challenge": q["code_challenge"], "redirect": redirect, "scope": q.get("scope", ""),
                                   "nonce": q.get("nonce"), "exp": time.time() + 60, "used": False}
                    loc = redirect + "?" + urlencode({"code": code, "state": q.get("state", "")})
                self.send_response(302)
                self.send_header("Location", loc)
                self.send_header("Content-Length", "0")
                return self.end_headers()
            if u.path == "/userinfo":
                if not self.bearer():
                    return self.send_json(401, {"error": "invalid_token"}, {"WWW-Authenticate": "Bearer"})
                return self.send_json(200, USER)
            if u.path == "/api/files":
                t = self.bearer()
                if not t:
                    return self.send_json(401, {"error": "invalid_token"}, {"WWW-Authenticate": 'Bearer error="invalid_token"'})
                return self.send_json(200, {"files": [{"id": "f1", "name": "relatorio.pdf"}, {"id": "f2", "name": "fotos"}], "scope": t["scope"]})
            if u.path == "/api/cut":
                return self.cut()
            if u.path == "/_test/mode":
                state["mode"] = q.get("m", "normal")
                return self.send_json(200, {"mode": state["mode"]})
            if u.path == "/_test/expire_all":
                for t in access.values():
                    t["exp"] = 0
                return self.send_json(200, {"expired": len(access)})
            if u.path == "/_test/stats":
                return self.send_json(200, dict(state, live_refresh=sum(1 for r in refresh.values() if not r["revoked"])))
        self.send_json(404, {"error": "not_found"})

    def do_POST(self):
        u = urlparse(self.path)
        f = self.form() if u.path != "/api/echo" else None
        with lock:
            if u.path == "/token" and state["mode"] == "cut_token":
                return self.cut()
            if u.path == "/token":
                if f.get("client_id") != CLIENT_ID:
                    return self.send_json(401, {"error": "invalid_client"})
                if f.get("grant_type") == "authorization_code":
                    c = codes.get(f.get("code", ""))
                    if not c or c["used"] or c["exp"] < time.time() or c["redirect"] != f.get("redirect_uri"):
                        return self.send_json(400, {"error": "invalid_grant", "error_description": "código inválido, usado ou expirado"})
                    c["used"] = True
                    verifier = f.get("code_verifier", "")
                    if b64u(hashlib.sha256(verifier.encode()).digest()) != c["challenge"]:
                        state["pkce_failures"] += 1
                        return self.send_json(400, {"error": "invalid_grant", "error_description": "PKCE não confere"})
                    return self.send_json(200, issue(c["scope"], c["nonce"], "openid" in c["scope"].split()))
                if f.get("grant_type") == "refresh_token":
                    r = refresh.get(f.get("refresh_token", ""))
                    if not r or r["revoked"]:
                        return self.send_json(400, {"error": "invalid_grant", "error_description": "refresh_token inválido ou revogado"})
                    r["revoked"] = True  # rotação: o antigo deixa de valer
                    state["refreshes"] += 1
                    return self.send_json(200, issue(r["scope"], None, False))
                return self.send_json(400, {"error": "unsupported_grant_type"})
            if u.path == "/revoke":
                tok = f.get("token", "")
                for table in (access, refresh):
                    if tok in table:
                        table[tok]["revoked"] = True
                        state["revoked"] += 1
                # o refresh revogado derruba os access tokens daquela concessão (simplificação: todos da usuária)
                if tok in refresh:
                    for t in access.values():
                        t["revoked"] = True
                return self.send_json(200, {})
            if u.path == "/api/echo":
                if not self.bearer():
                    return self.send_json(401, {"error": "invalid_token"})
                n = int(self.headers.get("Content-Length") or 0)
                body = self.rfile.read(n)
                return self.send_json(200, {"bytes": len(body), "sha256": hashlib.sha256(body).hexdigest(),
                                            "contentType": self.headers.get("Content-Type")})
        self.send_json(404, {"error": "not_found"})


if __name__ == "__main__":
    print(f"OIDC de teste em 127.0.0.1:{PORT} (o emulador chega por 10.0.2.2), emissor {ISSUER}", flush=True)
    # só a interface local: o emulador alcança o 127.0.0.1 do PC por 10.0.2.2; a rede da casa não enxerga este servidor
    ThreadingHTTPServer(("127.0.0.1", PORT), H).serve_forever()
