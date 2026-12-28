const form=document.querySelector('#admin-login');
const statusLine=document.querySelector('#login-status');
const resetButton=document.querySelector('#login-reset');
const emailInput=form.elements.email;
const resendButton=form.querySelector('[data-action="resend"]');
let resendAt=0, expiresAt=0;
let step='email', challengeId='', email='', busy=false;

function showStep(next) {
  step=next;
  for (const section of form.querySelectorAll('[data-step]')) {
    section.hidden=section.dataset.step!==next;
    section.querySelector('input').disabled=section.hidden;
  }
  updateCodeControls();
  resetButton.hidden=next==='email';
  form.querySelector('[data-step="'+next+'"] input').focus();
}

async function post(route, data) {
  const response=await fetch('/api/auth/'+route,{
    method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(data)
  });
  const payload=await response.json().catch(()=>({}));
  if (!response.ok) {
    const attempts=payload.attemptsRemaining;
    const hint=Number.isInteger(attempts)&&attempts>0?' Осталось попыток: '+attempts+'.':'';
    throw new Error((payload.error||'Не удалось продолжить вход.')+hint);
  }
  return payload;
}

async function startCaptcha() {
  const result=await post('captcha/create',{intent:'login',email});
  challengeId=result.challengeId;
  document.querySelector('#captcha-image').src=result.imageUrl;
  form.elements.captcha.value='';
  showStep('captcha');
}

function applyMailChallenge(challenge) {
  challengeId=challenge.challengeId;
  resendAt=Number(challenge.resendAt)||0;
  expiresAt=Number(challenge.expiresAt)||0;
  form.elements.code.value='';
  showStep('code');
  return 'Код отправлен на '+email+'. Проверьте также папку «Спам».';
}

function updateCodeControls() {
  const wait=Math.max(0,Math.ceil((resendAt-Date.now())/1000));
  const expired=expiresAt>0&&Date.now()>=expiresAt;
  resendButton.disabled=busy||wait>0;
  resendButton.textContent=wait?'Запросить новый код через '+wait+' с':'Отправить код ещё раз';
  const verify=form.querySelector('[data-step="code"] button[type="submit"]');
  verify.disabled=busy||expired;
  const hint=form.querySelector('#code-timing');
  hint.textContent=expired?'Код истёк. Запросите новое письмо.':'Код действует 5 минут.';
}

setInterval(()=>{if(step==='code')updateCodeControls();},1000);

async function submit() {
  if (step==='email') {
    email=emailInput.value.trim();
    await startCaptcha();
  } else if (step==='captcha') {
    const result=await post('captcha/verify',{challengeId,email,code:form.elements.captcha.value});
    return applyMailChallenge(result.mailChallenge);
  } else {
    await post('email/verify',{challengeId,code:form.elements.code.value});
    const session = await fetch('/api/state',{cache:'no-store'});
    if (session.ok && (await session.json()).isAdmin) {
      location.replace('/account#reviews');
      return;
    }
    showStep('email');
    throw new Error('Вход не подтверждён. Проверьте доступ к модерации и разрешите cookie для этого сайта.');
  }
}

async function run(action) {
  if (busy) return;
  busy=true;
  statusLine.textContent='Проверяем…';
  for (const button of form.querySelectorAll('button')) button.disabled=true;
  try {
    statusLine.textContent=await action()||'';
  } catch(error) {
    statusLine.textContent=error instanceof TypeError?'Не удалось подключиться. Проверьте интернет и повторите.':error.message;
  } finally {
    busy=false;
    for (const button of form.querySelectorAll('button')) button.disabled=false;
    updateCodeControls();
  }
}
form.addEventListener('submit',event=>{event.preventDefault();void run(submit);});
form.querySelector('[data-action="renew"]').addEventListener('click',()=>{void run(startCaptcha);});
resendButton.addEventListener('click',()=>{void run(async()=>applyMailChallenge((await post('email/resend',{challengeId})).mailChallenge));});
resetButton.addEventListener('click',()=>{
  challengeId='';
  resendAt=expiresAt=0;
  form.elements.captcha.value='';
  form.elements.code.value='';
  statusLine.textContent='';
  showStep('email');
});
