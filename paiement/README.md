# Serveur de licences Kinovra
Cloudflare Worker + KV. Voir worker.js (aucun secret dans le dépôt).
Flux : paiement Stripe → /merci.html?session_id=… → /redeem → code KV-XXXX-XXXX-XXXX → /activate (3 appareils max).
