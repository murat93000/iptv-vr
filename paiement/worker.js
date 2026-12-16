// Kinovra - serveur de licences et jumelage (pair/put, pair/get : donnees chiffrees cote client, 10 min) (Cloudflare Worker + KV). Secrets: STRIPE_KEY, SIGN_SECRET. Var: PAYMENT_LINK_ID. KV: LIC
const CORS={'Access-Control-Allow-Origin':'*','Access-Control-Allow-Methods':'POST,OPTIONS','Access-Control-Allow-Headers':'Content-Type'};
const J=(o,s=200)=>new Response(JSON.stringify(o),{status:s,headers:{'Content-Type':'application/json',...CORS}});
const B32='ABCDEFGHJKLMNPQRSTUVWXYZ23456789', RX=/^KV-[A-Z0-9]{4}-[A-Z0-9]{4}-[A-Z0-9]{4}$/;
async function mkCode(secret,sid){
  const k=await crypto.subtle.importKey('raw',new TextEncoder().encode(secret),{name:'HMAC',hash:'SHA-256'},false,['sign']);
  const h=new Uint8Array(await crypto.subtle.sign('HMAC',k,new TextEncoder().encode(sid)));
  let s=''; for(let i=0;i<12;i++) s+=B32[h[i]%32];
  return 'KV-'+s.slice(0,4)+'-'+s.slice(4,8)+'-'+s.slice(8,12);
}
const clean=d=>(d||[]).map(x=>typeof x==='string'?{id:x,n:'Appareil',t:0}:x);
export default{
  async fetch(req,env){
    if(req.method==='OPTIONS') return new Response(null,{status:204,headers:CORS});
    if(req.method!=='POST') return J({error:'POST seulement'},405);
    const u=new URL(req.url); let b={}; try{ b=await req.json(); }catch(e){}
    if(u.pathname==='/redeem'){
      const sid=String(b.session_id||''); if(!/^cs_(live|test)_[A-Za-z0-9]+$/.test(sid)) return J({error:'session invalide'},400);
      const r=await fetch('https://api.stripe.com/v1/checkout/sessions/'+sid,{headers:{Authorization:'Bearer '+env.STRIPE_KEY}});
      if(!r.ok) return J({error:'session introuvable'},404);
      const s=await r.json();
      if(s.payment_status!=='paid') return J({error:'paiement non confirme'},402);
      if(env.PAYMENT_LINK_ID && s.payment_link!==env.PAYMENT_LINK_ID) return J({error:'produit inattendu'},403);
      const code=await mkCode(env.SIGN_SECRET,sid);
      if(!(await env.LIC.get('c:'+code))) await env.LIC.put('c:'+code,JSON.stringify({sid,devs:[],t:Date.now()}));
      return J({code});
    }
    if(u.pathname==='/pair/put'||u.pathname==='/pair/get'){
      const id=String(b.id||''); if(!/^[A-Z2-9]{8}$/.test(id)) return J({ok:false,error:'id invalide'},400);
      if(u.pathname==='/pair/put'){
        const d=String(b.d||''); if(!d||d.length>6000) return J({ok:false,error:'donnees invalides'},400);
        if(await env.LIC.get('p:'+id)) return J({ok:false,error:'deja utilise'},409);
        await env.LIC.put('p:'+id,d,{expirationTtl:600}); return J({ok:true});
      }
      const d=await env.LIC.get('p:'+id); if(d) await env.LIC.delete('p:'+id); return J({ok:true,d:d||null});
    }
    const code=String(b.code||'').trim().toUpperCase(), dev=String(b.dev||'').slice(0,64);
    if(!RX.test(code)) return J({ok:false,error:'code invalide'},400);
    const raw=await env.LIC.get('c:'+code); if(!raw) return J({ok:false,error:'code inconnu'},404);
    const o=JSON.parse(raw); o.devs=clean(o.devs);
    if(o.revoked) return J({ok:false,error:'code revoque'},403);
    if(u.pathname==='/activate'){
      if(!dev) return J({ok:false,error:'appareil inconnu'},400);
      const n=String(b.name||'Appareil').slice(0,40), i=o.devs.findIndex(x=>x.id===dev);
      if(i>=0){ o.devs[i].t=Date.now(); o.devs[i].n=n; }
      else if(o.devs.length>=6) return J({ok:false,error:'6 appareils maximum',devices:o.devs.map(x=>({id:x.id,n:x.n,t:x.t}))},403);
      else o.devs.push({id:dev,n,t:Date.now()});
      await env.LIC.put('c:'+code,JSON.stringify(o)); return J({ok:true});
    }
    if(u.pathname==='/devices') return J({ok:true,devices:o.devs.map(x=>({id:x.id,n:x.n,t:x.t}))});
    if(u.pathname==='/release'){
      const id=String(b.id||''); o.devs=o.devs.filter(x=>x.id!==id);
      await env.LIC.put('c:'+code,JSON.stringify(o)); return J({ok:true,devices:o.devs.map(x=>({id:x.id,n:x.n,t:x.t}))});
    }
    return J({error:'inconnu'},404);
  }
};
