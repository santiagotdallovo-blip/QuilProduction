import argparse,hashlib,io,os,re,subprocess,sys,tempfile,zipfile
from pathlib import Path
arg=argparse.ArgumentParser(description='Executa scripts de um APK confiável do Quil. Use ambiente isolado sem dados privados.')
arg.add_argument('apk',type=Path)
arg.add_argument('--confiavel',action='store_true')
o=arg.parse_args()
p=o.apk.resolve()
with p.open('rb') as f:sha=hashlib.file_digest(f,'sha256').hexdigest()
print(p.name,sha,flush=True)
if not o.confiavel and sha!='4b2c38507f923cd4673f5c9044cae470272ee77f0e6f0427b2e12f6fcba63c35':arg.error('Confirme a origem do build próprio antes de usar --confiavel.')
here=Path(__file__).resolve().parent
def run(cmd,cwd):
 try:return subprocess.run(cmd,cwd=cwd,timeout=180,stderr=subprocess.STDOUT,stdout=subprocess.PIPE,encoding='utf8',errors='replace',env={**os.environ,'PYTHONUTF8':'1','NO_COLOR':'1'})
 except subprocess.TimeoutExpired as e:
  print('FALHA tempo excedido',e.cmd)
  return subprocess.CompletedProcess(cmd,124,'')
with tempfile.TemporaryDirectory() as td:
 root=Path(td)
 with zipfile.ZipFile(p) as z:
  for x in z.namelist():
   if x.startswith('assets/sdk/') or x=='assets/quil-sdk.js':z.extract(x,root)
  with zipfile.ZipFile(io.BytesIO(z.read('assets/skill/quil-app-builder.zip')))as skill:skill.extractall(root)
 q=root/'quil-app-builder'
 orig=run([sys.executable,str(here/'verificar.py'),str(p),'--confiavel'],root)
 print(orig.stdout)
 base=orig.returncode==0 and '17 de 17' in orig.stdout
 print('OK' if base else 'FALHA','continuidade dos 17 casos')
 cases=run(['node',str(here/'casos.mjs'),str(root)],root)
 print(cases.stdout)
 ids=set(re.findall(r'^OK (N[1235]) ',cases.stdout,re.M))
 tests=sorted((q/'tests').glob('*.mjs'))
 if not tests:sys.exit('FALHA N4 suíte ausente')
 suite=run(['node','--test','--test-reporter=tap',*[str(x) for x in tests]],q)
 print(suite.stdout)
 passed=re.search(r'^# pass (\d+)',suite.stdout,re.M)
 ok=suite.returncode==0 and passed and int(passed.group(1))>=46 and not re.search(r'^# (skipped|todo|cancelled) [1-9]',suite.stdout,re.M)
 print('OK' if ok else 'FALHA','N4 suíte autônoma extraída')
 if ok:ids.add('N4')
 print(len(ids),'de 5 grupos locais aprovados. Sem teste Android. Verifique também os controles e a cobertura.')
 sys.exit(0 if base and len(ids)==5 and cases.returncode==0 else 1)
