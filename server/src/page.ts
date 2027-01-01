/** The sign-in page a phone opens from the TV's QR code. */
export const PAGE = `<!doctype html><html lang="en"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Sign in to Couchside</title>
<style>
body{margin:0;background:#10171a;color:#eaf1ee;font:17px/1.5 system-ui,sans-serif}
main{max-width:26rem;margin:0 auto;padding:2.5rem 1.25rem}
h1{font-size:1.6rem;font-weight:500;margin:0 0 .5rem}
p{color:#9aadab;margin:.5rem 0}label{display:block;margin:1.5rem 0 .4rem}
#c{font:600 1.5rem ui-monospace,monospace;letter-spacing:.12em;color:#8fe3c0}
input{width:100%;box-sizing:border-box;padding:.9rem;font-size:1.1rem;border-radius:.6rem;border:1px solid #9aadab;background:#1d282c;color:inherit}
button{width:100%;margin-top:1rem;padding:.9rem;font-size:1.05rem;font-weight:600;border:0;border-radius:.6rem;background:#8fe3c0;color:#0b1b15}
button:disabled{opacity:.5}#m{min-height:1.5rem;color:#ffc98a}[hidden]{display:none}
</style>
<main><h1>Sign in to Couchside</h1>
<div id="intro"><p>Your TV should be showing this code:</p><p id="c"></p><p>If it isn't, close this page.</p></div>
<form id="a"><label for="e">Email</label><input id="e" type="email" autocomplete="email" required><button>Email me a code</button></form>
<form id="b" hidden><label for="d">6-digit code from the email</label><input id="d" inputmode="numeric" autocomplete="one-time-code" maxlength="6" required><button>Sign in on the TV</button></form>
<p id="m" role="status"></p></main>
<script>
const $=i=>document.getElementById(i),code=(new URLSearchParams(location.search).get('code')||'').toUpperCase();let login;
if(/^[A-Z0-9]{8}$/.test(code))$('c').textContent=code.slice(0,4)+'-'+code.slice(4);
else{$('a').hidden=$('intro').hidden=true;$('m').textContent='Open this page by scanning the QR code on your TV.'}
async function send(f,path,body){const b=f.querySelector('button');b.disabled=true;$('m').textContent='';
try{const r=await fetch(path,{method:'POST',headers:{'content-type':'application/json'},body:JSON.stringify(body)});
const j=await r.json();if(r.ok)return j;$('m').textContent=j.error}
catch(x){$('m').textContent="Couldn't connect. Try again."}finally{b.disabled=false}}
$('a').onsubmit=async e=>{e.preventDefault();const j=await send(e.target,'/link/email',{code,email:$('e').value});
if(j){login=j.login;$('a').hidden=true;$('b').hidden=false;$('d').focus();$('m').textContent='Code sent. Check your inbox and spam folder.'}};
$('b').onsubmit=async e=>{e.preventDefault();const j=await send(e.target,'/link/verify',{login,digits:$('d').value.trim()});
if(j){$('b').hidden=$('intro').hidden=true;$('m').textContent="You're signed in. Look at your TV."}};
</script></html>`
