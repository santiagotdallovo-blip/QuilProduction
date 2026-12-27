# Inventário dos pacotes do Linux nativo (dpkg/apt do Termux). Só leitura: não instala nada e não usa a rede.
# Saída, uma linha por pacote (separada por TAB): nome, versão, arquitetura, tamanho instalado (KiB), manual (0/1),
# sha256 do .deb, arquivo no repositório, tamanho do .deb, licença, de onde veio a licença (symlink|texto|nenhuma),
# camada (bootstrap = veio de fábrica na mesma versão | app = instalado ou atualizado depois | desconhecida = sem linha de base).
# A primeira linha é "#base<TAB><endereço do repositório>".
export LC_ALL=C
P="${PREFIX:-/data/data/com.termux/files/usr}"
LISTS=$(ls "$P"/var/lib/apt/lists/*_Packages 2>/dev/null | head -1)
[ -n "$LISTS" ] || LISTS=/dev/null
BASELINE="$P/var/lib/dpkg/status.quil-bootstrap"
[ -f "$BASELINE" ] || BASELINE=/dev/null
printf '#base\t%s\n' "$(awk '/^deb /{print $2; exit}' "$P/etc/apt/sources.list" 2>/dev/null)"

# Licenças. Fontes, da mais exata para a mais aproximada (a coluna "origem" diz qual):
#  symlink : o Termux liga o "copyright" do pacote a share/LICENSES/<identificador SPDX>.txt (exato)
#  texto   : reconhecido por frases típicas dos arquivos de licença do pacote (aproximado; vários -> "A AND B", vale a mais restritiva)
#  herdada : o pacote não traz licença própria; vale a do pacote de onde ele foi separado (tabela fixa abaixo)
licenses() {
  find "$P/share/doc" -mindepth 2 -maxdepth 2 -name copyright -type l -printf '%h\t%l\n' 2>/dev/null | while IFS=$'\t' read -r d t; do
    t=${t##*/}; printf '%s\t%s\tsymlink\n' "${d##*/}" "${t%.txt}"
  done
  find "$P/share/doc" -mindepth 2 -maxdepth 2 -type f \( -iname 'copyright' -o -iname 'license*' -o -iname 'licence*' -o -iname 'copying*' -o -iname 'notice*' \) 2>/dev/null | xargs -r awk '
    function add(id) { if (!(id in seen)) { seen[id] = 1; ids = ids (ids == "" ? "" : " AND ") id; n++ } }
    function emit(   p, k, name) {
      if (cur == "") return
      k = split(cur, p, "/"); name = p[k - 1]
      t = txt; ids = ""; delete seen; n = 0
      lgpl = (t ~ /gnu lesser general public license/ || t ~ /gnu library general public license/)
      if (t ~ /unicode/ && t ~ /data files/ && t ~ /permission is hereby granted, free of charge/) add("Unicode-3.0")
      else if (t ~ /permission is hereby granted, free of charge/) add("MIT")
      if (t ~ /apache license/ && t ~ /version 2\.0/) add(t ~ /llvm exception/ ? "Apache-2.0 WITH LLVM-exception" : "Apache-2.0")
      if (lgpl) add(t ~ /version 3/ ? "LGPL-3.0" : "LGPL-2.1")
      else if (t ~ /gnu general public license/) add(t ~ /version 3/ ? "GPL-3.0" : "GPL-2.0")
      if (t ~ /mozilla public license/) add("MPL-2.0")
      if (t ~ /redistribution and use in source and binary forms/) {
        if (t ~ /origin of this software must not be misrepresented/) add("bzip2-1.0.6")
        else add(t ~ /(neither the name|the names? of .* may not be used|endorse or promote)/ ? "BSD-3-Clause" : "BSD-2-Clause")
      }
      if (t ~ /permission to use, copy, modify, and\/or distribute this software for any purpose with or without fee/) add("ISC")
      else if (t ~ /permission to use, copy, modify, and distribute this software for any purpose with or without fee is hereby granted/) add("curl")
      if (t ~ /this software is provided .as-is./ && t ~ /freely, subject to the following restrictions/) add("Zlib")
      if (t ~ /python software foundation license/ || (t ~ /psf/ && t ~ /license agreement/)) add("PSF-2.0")
      if (t ~ /boost software license/) add("BSL-1.0")
      if (n == 0 && t ~ /public domain/) add("LicenseRef-PublicDomain")
      if (n > 0) printf "%s\t%s\ttexto\n", name, ids
    }
    FNR == 1 { emit(); cur = FILENAME; txt = "" }
    FNR <= 200 { l = tolower($0); gsub(/[ \t\r]+/, " ", l); txt = txt " " l }
    END { emit() }
  '
}

awk -F'\t' '
  function flush() {
    if (pkg != "" && (pkg in ver) && ver[pkg] == version && arch[pkg] == archf) { sha[pkg] = sha256; fn[pkg] = filename; sz[pkg] = size }
    pkg = ""; version = ""; archf = ""; sha256 = ""; filename = ""; size = ""
  }
  FILENAME == ARGV[1] { man[$0] = 1; next }
  FILENAME == ARGV[2] { if ($5 ~ /^ii/) { ver[$1] = $2; arch[$1] = $3; isz[$1] = $4 } next }
  FILENAME == ARGV[3] {
    if ($0 == "") { flush(); next }
    if ($0 ~ /^Package: /) pkg = substr($0, 10)
    else if ($0 ~ /^Version: /) version = substr($0, 10)
    else if ($0 ~ /^Architecture: /) archf = substr($0, 15)
    else if ($0 ~ /^SHA256: /) sha256 = substr($0, 9)
    else if ($0 ~ /^Filename: /) filename = substr($0, 11)
    else if ($0 ~ /^Size: /) size = substr($0, 7)
    next
  }
  FILENAME == ARGV[4] {
    if (src[$1] == "symlink" && $3 != "symlink") next
    if ($3 == "symlink" && src[$1] != "symlink") { lic[$1] = $2; src[$1] = "symlink"; next }
    if (!($1 in lic)) { lic[$1] = $2; src[$1] = $3; next }
    if (index(" AND " lic[$1] " AND ", " AND " $2 " AND ") == 0) lic[$1] = lic[$1] " AND " $2
    next
  }
  FILENAME == ARGV[5] {
    if ($0 == "") { if (bp != "") basever[bp] = bv; bp = ""; bv = ""; next }
    if ($0 ~ /^Package: /) bp = substr($0, 10)
    else if ($0 ~ /^Version: /) bv = substr($0, 10)
    next
  }
  END {
    flush()
    if (bp != "") basever[bp] = bv
    split("curl:libcurl bzip2:libbz2 xz-utils:liblzma clang:libllvm lld:libllvm llvm:libllvm libcompiler-rt:libllvm python-tkinter:python ncurses-ui-libs:ncurses libsmartcols:util-linux", pairs, " ")
    for (i in pairs) { split(pairs[i], kv, ":"); if (!(kv[1] in lic) && (kv[2] in lic)) { lic[kv[1]] = lic[kv[2]]; src[kv[1]] = "herdada:" kv[2] } }
    for (n in ver) {
      layer = (ARGV[5] == "/dev/null") ? "desconhecida" : (((n in basever) && basever[n] == ver[n]) ? "bootstrap" : "app")
      printf "%s\t%s\t%s\t%s\t%d\t%s\t%s\t%s\t%s\t%s\t%s\n", n, ver[n], arch[n], isz[n], (n in man) ? 1 : 0, sha[n], fn[n], sz[n], lic[n], (n in src) ? src[n] : "nenhuma", layer
    }
  }
' <(apt-mark showmanual 2>/dev/null) \
  <(dpkg-query -W -f='${Package}\t${Version}\t${Architecture}\t${Installed-Size}\t${db:Status-Abbrev}\n' 2>/dev/null) \
  "$LISTS" \
  <(licenses) \
  "$BASELINE"
