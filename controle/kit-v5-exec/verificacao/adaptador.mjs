import fs from 'node:fs'
import path from 'node:path'
import vm from 'node:vm'
import {pathToFileURL} from 'node:url'
const [work,target]=process.argv.slice(2)
const {validate}=await import(pathToFileURL(path.join(work,'quil-app-builder/scripts/validate.mjs')).href)
const {errors,warnings}=validate(target)
const read=file=>fs.readFileSync(path.join(work,'assets',file),'utf8')
const modules=fs.readdirSync(path.join(work,'assets/sdk')).filter(s=>s.endsWith('.js')).sort().map(f=>read('sdk/'+f)).join('\n')
const sdk=read('quil-sdk.js').replace('/*@modules*/',()=>modules)
let tensors=null
if(path.basename(target)==='control'){
 const bridge={postMessage(message){
  const {m,id}=JSON.parse(message)
  const result=m==='models.load'?{sid:'abc',accelerator:{effective:'cpu'}}:m==='models.run'?{outputs:[{name:'_meta',dims:[1],type:'float32',path:'tensor.raw'},{name:'Y',dims:[1],type:'float32',path:'y.raw'}],ms:8,runMs:4}:{}
  this.onmessage({data:JSON.stringify({id,ok:true,result})})
 }}
 const context={window:{addEventListener(){},__quilNative:bridge},document:{readyState:'loading',addEventListener(){}},HTMLAnchorElement:class{},TextDecoder,TextEncoder}
 vm.runInNewContext(sdk,context,{timeout:3000})
 const model=await context.window.Quil.models.load('modelo.onnx',{accelerator:'cpu'})
 const data=await model.run({X:{path:'x.raw',dims:[1],type:'float32'}})
 tensors=data._meta?.path==='tensor.raw' && data.Y?.path==='y.raw'
}
process.stdout.write(JSON.stringify({errors,warnings,tensors}))
