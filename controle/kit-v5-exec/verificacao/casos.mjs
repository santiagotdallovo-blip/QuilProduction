import fs from 'node:fs'
import path from 'node:path'
import os from 'node:os'
import vm from 'node:vm'
import {pathToFileURL} from 'node:url'
import {webcrypto} from 'node:crypto'
const root=path.resolve(process.argv[2]||'b11')
const assets=path.join(root,'assets')
const q=path.join(root,'quil-app-builder')
const {validate, API, NEXUS_LIMITS}=await import(pathToFileURL(path.join(q,'scripts/validate.mjs')).href)
console.log('versão',API.version, NEXUS_LIMITS)
const base=fs.mkdtempSync(path.join(os.tmpdir(),'teste-quil-'))
function sample(name,code,v,perms=[]){
const dir=path.join(base,name)
fs.mkdirSync(dir)
const manifest={id:'br.exemplo.teste',name:'Teste',version:'1.0.0',minQuil:v,permissions:perms,display:'immersive'}
fs.writeFileSync(path.join(dir,'quil.json'),JSON.stringify(manifest))
fs.writeFileSync(path.join(dir,'index.html'),'<!doctype html><html lang="pt-BR"><meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover"><body><main>Teste</main><script>if(window.Quil){'+code+'}</script></body></html>')
const r=validate(dir)
return [...r.errors,...r.warnings]
}
const check=(id,ok,detalhe)=>{console.log(ok?'OK':'FALHA',id,detalhe);if(!ok)process.exitCode=1}
try{
const diag=msgs=>msgs.some(x=>/nexus/i.test(x)&&/permiss|declar|manifest|permission/i.test(x))
const p=['Quil.nexus.list()','Quil.nexus.invoke("imagem.ocr",{})']
const a=p.map((c,i)=>diag(sample('falta'+i,c,'4.11.0')))
const b=p.map((c,i)=>diag(sample('tem'+i,c,'4.11.0',['nexus'])))
const ex=diag(sample('exports','Quil.nexus.exports()','4.11.0'))
check('N2',a.every(Boolean)&&!b.some(Boolean)&&!ex,JSON.stringify({falta:a,comPermissao:b,exports:ex}))
const erro=x=>x.some(t=>/report/i.test(t)&&/4\.9|minquil|versão/i.test(t))
const falso=erro(sample('local','const local={report(){return 42}};local.report();Quil.models.load("modelo.onnx")','4.8.0'))
const real=erro(sample('real','async function run(){const m=await Quil.models.load("modelo.onnx");return m.report()}','4.8.0'))
check('N3',!falso&&real,JSON.stringify({falso,real}))
const examples=fs.readdirSync(path.join(q,'examples')).filter(x=>x.endsWith('.html'))
const must=['arquivos-na-rede','cofre-de-notas','estudio-linux','estudio-python','nexus-consumidor','nexus-leitor','orbita-drive','shell-lab','terminal-serial']
const faltam=must.filter(x=>!examples.includes(x+'.html'))
let issues=0
for(const f of examples){
const v=validate(path.join(q,'examples',f))
issues+=v.errors.length+v.warnings.length
if(v.errors.length+v.warnings.length)console.log(f,v.errors.length,'erros',v.warnings.length,'avisos')
}
check('N5',!faltam.length&&issues===0,JSON.stringify({exemplos:examples.length,faltam,issues}))
}finally{fs.rmSync(base,{recursive:true,force:true})}
const read=f=>fs.readFileSync(path.join(assets,f),'utf8')
const code=read('quil-sdk.js').replace('/*@modules*/',()=>fs.readdirSync(path.join(assets,'sdk')).filter(f=>f.endsWith('.js')).sort().map(f=>read('sdk/'+f)).join('\n'))
const calls=[]
let release
const bridge={postMessage(message){
 const {id,m}=JSON.parse(message)
 calls.push(m)
 const respond=result=>this.onmessage({data:JSON.stringify({id,ok:true,result})})
 if(m==='fs.openRead'){release=()=>respond({handle:'abc'});return}
 respond(m==='nexus.cancel'?{cancelled:false}:{output:{text:'demo'}})
}}
const ctx={window:{addEventListener(){},__quilNative:bridge},document:{readyState:'loading',addEventListener(){}},HTMLAnchorElement:class{},TextDecoder,TextEncoder,crypto:webcrypto}
vm.runInNewContext(code,ctx,{timeout:2500})
const results={}
if(!ctx.window.Quil?.nexus?.invoke)throw Error('SDK sem Nexus')
if(ctx.window.Quil.nexus){
 for(const when of ['antes','durante','normal']){
  calls.length=0;release=undefined
  const c=new AbortController()
  if(when==='antes')c.abort()
  const result=ctx.window.Quil.nexus.invoke('imagem.ocr',{}, {files:{imagem:{path:'foto.png'}},signal:c.signal}).then(()=> 'resolveu',e=>e.code||e.message)
  await new Promise(resolve=>setImmediate(resolve))
  if(when==='durante')c.abort()
  if(release)release()
  const out=await result
  await new Promise(resolve=>setImmediate(resolve))
  results[when]={out,trace:[...calls],inv:calls.filter(x=>x==='nexus.invoke').length,open:calls.filter(x=>x==='fs.openRead').length,close:calls.filter(x=>x==='files.close').length}
 }
}
const {antes,durante,normal}=results
check('N1',antes.out==='cancelled'&&!antes.inv&&!antes.open&&durante.open===1&&durante.close===1&&durante.out==='cancelled'&&!durante.inv&&normal.out==='resolveu'&&normal.inv===1&&normal.close===1,JSON.stringify(results))
