/* Pure offline file format. The ID is the SHA-256 of a fixed UTF-8 JSON tuple.
 * This also works in file:// viewers without crypto.subtle. No global I/O. */
const ClipFile=(()=>{
  const schema='omniflow.clip/v1', maxBytes=32*1024, maxText=4000;
  const encoder=new TextEncoder();
  const size=s=>Array.from(s).length;
  const exact=(o,keys)=>!!o&&typeof o==='object'&&!Array.isArray(o)&&
    Object.keys(o).length===keys.length&&keys.every(k=>Object.hasOwn(o,k));
  function field(s,limit,name){
    if(typeof s!=='string'||!s.trim()||/^[\s\u200b-\u200d\u2060\ufeff]*$/u.test(s))
      throw new Error(name+'不能为空。');
    if(/[\ud800-\udfff]/u.test(s))throw new Error(name+'包含无效的 Unicode 字符。');
    if(size(s)>limit)throw new Error(name+'最多 '+limit+' 个字符。');
    return s
  }
  // The input is bounded by the three field limits, far below 2^32 bits.
  function digest(bytes){
    const k=[
      0x428a2f98,0x71374491,0xb5c0fbcf,0xe9b5dba5,0x3956c25b,0x59f111f1,0x923f82a4,0xab1c5ed5,
      0xd807aa98,0x12835b01,0x243185be,0x550c7dc3,0x72be5d74,0x80deb1fe,0x9bdc06a7,0xc19bf174,
      0xe49b69c1,0xefbe4786,0x0fc19dc6,0x240ca1cc,0x2de92c6f,0x4a7484aa,0x5cb0a9dc,0x76f988da,
      0x983e5152,0xa831c66d,0xb00327c8,0xbf597fc7,0xc6e00bf3,0xd5a79147,0x06ca6351,0x14292967,
      0x27b70a85,0x2e1b2138,0x4d2c6dfc,0x53380d13,0x650a7354,0x766a0abb,0x81c2c92e,0x92722c85,
      0xa2bfe8a1,0xa81a664b,0xc24b8b70,0xc76c51a3,0xd192e819,0xd6990624,0xf40e3585,0x106aa070,
      0x19a4c116,0x1e376c08,0x2748774c,0x34b0bcb5,0x391c0cb3,0x4ed8aa4a,0x5b9cca4f,0x682e6ff3,
      0x748f82ee,0x78a5636f,0x84c87814,0x8cc70208,0x90befffa,0xa4506ceb,0xbef9a3f7,0xc67178f2
    ];
    const rotate=(x,n)=>(x>>>n)|(x<<(32-n));
    const state=new Uint32Array([0x6a09e667,0xbb67ae85,0x3c6ef372,0xa54ff53a,
      0x510e527f,0x9b05688c,0x1f83d9ab,0x5be0cd19]);
    const padded=new Uint8Array(Math.ceil((bytes.length+9)/64)*64);
    padded.set(bytes);padded[bytes.length]=0x80;
    const view=new DataView(padded.buffer);
    view.setUint32(padded.length-4,bytes.length*8);
    const words=new Uint32Array(64);
    for(let start=0;start<padded.length;start+=64){
      for(let i=0;i<16;i++)words[i]=view.getUint32(start+4*i);
      for(let i=16;i<64;i++){
        const x=words[i-15],y=words[i-2];
        words[i]=words[i-16]+(rotate(x,7)^rotate(x,18)^(x>>>3))+words[i-7]+(rotate(y,17)^rotate(y,19)^(y>>>10))
      }
      let [a,b,c,d,e,f,g,h]=state;
      for(let i=0;i<64;i++){
        const t1=h+(rotate(e,6)^rotate(e,11)^rotate(e,25))+((e&f)^(~e&g))+k[i]+words[i];
        const t2=(rotate(a,2)^rotate(a,13)^rotate(a,22))+((a&b)^(a&c)^(b&c));
        h=g;g=f;f=e;e=(d+t1)>>>0;d=c;c=b;b=a;a=(t1+t2)>>>0
      }
      [a,b,c,d,e,f,g,h].forEach((x,i)=>{state[i]+=x})
    }
    return Array.from(state,x=>x.toString(16).padStart(8,'0')).join('')
  }
  function checkFields(title,text,label){
    field(title,120,'标题');field(text,maxText,'摘录');field(label,120,'来源')
  }
  function validate(clip){
    if(!exact(clip,['schema','id','title','text','source'])||!exact(clip.source,['label']))
      throw new Error('摘录字段不符合约定。');
    if(clip.schema!==schema||typeof clip.id!=='string'||!/^clip_[0-9a-f]{12,64}$/.test(clip.id))
      throw new Error('摘录格式或编号有误。');
    checkFields(clip.title,clip.text,clip.source.label)
  }
  function serialize(clip){
    validate(clip);
    const json=JSON.stringify(clip,null,2)+'\n';
    const bytes=encoder.encode(json).byteLength;
    if(bytes>maxBytes)throw new Error('文件超过 32 KiB，无法导出。');
    return Object.freeze({json,bytes})
  }
  function create(title,text,label){
    checkFields(title,text,label);
    const identity=encoder.encode(JSON.stringify([schema,title,text,label]));
    const id='clip_'+digest(identity);
    const clip=Object.freeze({schema,id,title,text,source:Object.freeze({label})});
    const filename='omniflow-clip-'+id.slice(5,21)+'.json';
    return Object.freeze({clip,filename,...serialize(clip)})
  }
  return Object.freeze({create,serialize,maxBytes,maxText,size})
})();
