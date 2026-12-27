"""Lista os pacotes instalados na imagem com versão, licença e o commit do código-fonte (Alpine aports).

Uso: python3 -I inventario.py <rootfs/lib/apk/db/installed> <saida.json>
"""
import json
import sys


def main():
    packages = []
    for block in open(sys.argv[1], encoding="utf-8").read().split("\n\n"):
        fields = {}
        for line in block.splitlines():
            if len(line) > 1 and line[1] == ":" and line[0] not in fields:
                fields[line[0]] = line[2:]
        if "P" not in fields:
            continue
        commit = fields.get("c", "")
        packages.append({
            "nome": fields["P"],
            "versao": fields.get("V", ""),
            "licenca": fields.get("L", ""),
            "origem": fields.get("o", fields["P"]),
            "fonte": f"https://gitlab.alpinelinux.org/alpine/aports/-/commit/{commit}" if commit else "https://gitlab.alpinelinux.org/alpine/aports",
        })
    packages.sort(key=lambda p: p["nome"])
    with open(sys.argv[2], "w", encoding="utf-8") as out:
        json.dump(packages, out, ensure_ascii=False, indent=1)
    print(f"{len(packages)} pacotes no inventario")


if __name__ == "__main__":
    main()
