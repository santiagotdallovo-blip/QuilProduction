# Inventário dos pacotes da Alpine (Linux do Quil e máquina virtual). Só leitura do banco do apk: nada é instalado, sem rede nem Python.
# Saída, separada por linhas "##": o /etc/apk/world; por pacote, só as linhas de identificação do banco (o SDK monta a lista); o que a
# instalação do Linux do Quil trouxe (nome e versão).
D=/lib/apk/db/installed; [ -f "$D" ] || D=/usr/lib/apk/db/installed
cat /etc/apk/world 2>/dev/null; printf '\n##\n'
grep -E '^([CPVASILUo]:|$)' "$D"; printf '\n##\n'
cat /etc/apk/quil-base.txt 2>/dev/null; exit 0
