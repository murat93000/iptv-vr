// Kinovra – serveur de licences (Cloudflare Worker + KV)
// Secrets (Cloudflare) : STRIPE_KEY (clé restreinte, lecture des sessions Checkout), SIGN_SECRET (texte long aléatoire)
// Variable : PAYMENT_LINK_ID (optionnel, id plink_... du lien de paiement Premium)
// Liaison KV : LIC
const CORS={'Access-Control-Allow-Origin':'*','Access-Control-Allow-Methods':'POST,OPTIONS','Access-Control-Allow-Headers':'Content-Type'};
const J=(o,s=200)=>new Response(JSON.stringify(o),{status:s,headers:{'Content-Type':'application/json',...CORS}});
const B32='ABCDEFGHJKLMNPQRSTUVWXYZ23456789';
async function mkCode(secret,sid){
  const k=await crypto.subtle.importKey('raw',new TextEncoder().encode(secret),{name:'HMAC',hash:'SHA-256'},false,['sign']);
  const h=new Uint8Array(await crypto.subtle.sign('HMAC',k,new TextEncoder().encode(sid)));
  let s=''; for(let i=0;i<12;i++) s+=B32[h[i]%32];
  return 'KV-'+s.slice(0,4)+'-'+s.slice(4,8)+'-'+s.slice(8,12);
}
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
      if(s.payment_status!=='paid') return J({error:'paiement non confirmé'},402);
      if(env.PAYMENT_LINK_ID && s.payment_link!==env.PAYMENT_LINK_ID) return J({error:'produit inattendu'},403);
      const code=await mkCode(env.SIGN_SECRET,sid);
      if(!(await env.LIC.get('c:'+code))) await env.LIC.put('c:'+code,JSON.stringify({sid,devs:[],t:Date.now()}));
      return J({code});
    }
    if(u.pathname==='/activate'){
      const code=String(b.code||'').trim().toUpperCase(), dev=String(b.dev||'').slice(0,64);
      if(!/^KV-[A-Z0-9]{4}-[A-Z0-9]{4}-[A-Z0-9]{4}$/.test(code)||!dev) return J({ok:false,error:'code invalide'},400);
      const raw=await env.LIC.get('c:'+code); if(!raw) return J({ok:false,error:'code inconnu'},404);
      const o=JSON.parse(raw);
      if(o.revoked) return J({ok:false,error:'code révoqué'},403);
      if(!o.devs.includes(dev)){ if(o.devs.length>=3) return J({ok:false,error:'3 appareils maximum'},403); o.devs.push(dev); await env.LIC.put('c:'+code,JSON.stringify(o)); }
      return J({ok:true});
    }
    return J({error:'inconnu'},404);
  }
};
