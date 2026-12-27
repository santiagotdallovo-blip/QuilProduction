# Mede ou confere o depósito de rodas do app. $1 = id, $2 = pip_store.py, $3 = lock | check. stdin: JSON do pip_store.py
B="$HOME/quil/$1"; V="$B/venv/bin/python"
[ -x "$V" ] || { printf '{"mode":"%s","results":[],"problems":[{"code":"manager_missing","detail":"nao ha ambiente pip neste app"}]}\n' "$3"; exit 0; }
mkdir -p "$B/store/pip"
export QUIL_STORE="$B/store/pip"
exec "$V" -I -c "$2" "$3"
