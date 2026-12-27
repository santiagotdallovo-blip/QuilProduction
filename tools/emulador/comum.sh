# Variáveis comuns dos scripts de teste no emulador (use com: . "$(dirname "$0")/comum.sh").
export MSYS_NO_PATHCONV=1
ADB="${ADB:-$(cygpath -u "$LOCALAPPDATA")/Android/Sdk/platform-tools/adb.exe}"
PKG="${PKG:-com.santiovox.quilproduction.debug}"
UIXML=/sdcard/quil-ui.xml
# Texto da tela (uiautomator) numa única string.
tela() { timeout 30 "$ADB" shell uiautomator dump $UIXML >/dev/null 2>&1; timeout 20 "$ADB" shell cat $UIXML 2>/dev/null | tr -d '\r'; }
