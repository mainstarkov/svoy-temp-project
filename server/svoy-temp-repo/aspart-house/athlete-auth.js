const identity = document.querySelector("#identity");
const verification = document.querySelector("#verification");
const profile = document.querySelector("#profile");
const modeLink = document.querySelector("#switch-mode");
const notice = document.querySelector("#notice");
const captcha = document.querySelector("#captcha");
const google = document.querySelector("#google");
const renew = document.querySelector("#renew");
const code = verification.elements.code;
const flow = new URLSearchParams(location.search).get("aspart");
const prefersDark = matchMedia("(prefers-color-scheme: dark)");
let request, challenge, phase, busy;

const themeButton = document.querySelector("#auth-theme");
const compactHeader=matchMedia("(max-width:540px)");
function placeTheme(){
  if(compactHeader.matches) document.querySelector(".access-bar").prepend(themeButton);
  else document.querySelector("header").append(themeButton);
}
placeTheme();
compactHeader.addEventListener("change",placeTheme);
const themeKey = "svoy-landing-theme";
let chosenTheme;
try { chosenTheme = localStorage.getItem(themeKey); } catch {}

function theme() {
  const dark = chosenTheme === "dark" || (chosenTheme !== "light" && prefersDark.matches);
  document.documentElement.dataset.theme = dark ? "dark" : "light";
  themeButton.setAttribute("aria-pressed", String(dark));
  themeButton.textContent = dark ? "☀" : "☾";
}
themeButton.addEventListener("click", () => {
  chosenTheme = document.documentElement.dataset.theme === "dark" ? "light" : "dark";
  try { localStorage.setItem(themeKey, chosenTheme); } catch {}
  theme();
});
window.addEventListener("storage", event => {
  if (event.key !== themeKey && event.key !== null) return;
  chosenTheme = event.newValue;
  theme();
});
theme();
prefersDark.addEventListener("change", theme);

function message(text = "") {
  notice.textContent = text;
  notice.hidden = !text;
}

const modes = document.querySelectorAll("#auth-modes a");
const heading = document.querySelector("#auth-title");
const description = document.querySelector("#description");
const identitySubmit = identity.querySelector("button");
let viewRevision = 0;

function showIdentity() {
  viewRevision++;
  factor.hidden=true;
  const register=location.hash==="#registration";
  const emailForm=register||location.hash==="#email";
  stage(emailForm?1:0);
  modes[0].hidden=!register;
  modes[1].hidden=register;
  modes[1].textContent=coach?"Создать аккаунт тренера":"Создать аккаунт";
  document.querySelector("#auth-modes").hidden=false;
  profile.hidden=profile.disabled=!register;
  heading.textContent=register?(coach?"Регистрация тренера":"Регистрация спортсмена"):emailForm?"Вход по почте":coach?"Вход для тренеров":"Вход для спортсменов";
  description.textContent=register?"Введите имя, фамилию и почту. Затем нажмите «Продолжить».":emailForm?"Введите почту аккаунта и нажмите «Продолжить».":"Привет! Я Рико. Войдите или создайте аккаунт.";
  identitySubmit.textContent = "Продолжить";
  identity.hidden = !emailForm;
  modeLink.hidden = emailForm;
  google.hidden = emailForm;
  verification.hidden = true;
  message();
}

function showChallenge(next, nextPhase) {
  document.querySelector("#auth-modes").hidden = true;
  heading.textContent = nextPhase === "captcha" ? "Проверка безопасности" : "Проверьте почту";
  description.textContent = nextPhase === "captcha" ? "Введите шесть цифр с картинки и нажмите «Подтвердить». Код придёт на почту." : "Откройте письмо, введите код и нажмите «Подтвердить».";
  stage(nextPhase==="captcha"?2:3);
  challenge = next;
  phase = nextPhase;
  identity.hidden = modeLink.hidden = google.hidden = true;
  verification.hidden = false;
  captcha.hidden = phase !== "captcha";
  if (captcha.hidden) captcha.removeAttribute("src");
  else captcha.src = challenge.imageUrl;
  code.value = "";
  code.inputMode = "numeric";
  cells(code,6);
  code.autocomplete = phase === "captcha" ? "off" : "one-time-code";
  document.querySelector("#code-label span").textContent = phase === "captcha" ? "Код с картинки" : "Код из письма";
  renew.textContent = phase === "captcha" ? "Обновить картинку" : "Отправить код ещё раз";
  message(phase === "email" ? "Код отправлен на " + challenge.email : "");
  code.focus();
}

async function post(path, payload) {
  const response = await fetch("/api/auth/" + path, {
    method: "POST",
    headers: {"Content-Type":"application/json"},
    body: JSON.stringify(payload),
  });
  const data = await response.json();
  if(!response.ok&&response.status===422){
    const target=factor.hidden?code:proof;
    if(!target.disabled)target.setAttribute("aria-invalid","true");
  }
  if (!response.ok) throw new Error(data.error || "Попробуй ещё раз.");
  return data;
}

async function run(action) {
  if (busy) return;
  busy = true;
  const buttons = document.querySelectorAll("form button, #google");
  buttons.forEach(button => button.disabled = true);
  const revision = viewRevision;
  message();
  try { await action(); }
  catch (error) { if (revision === viewRevision) message(error instanceof TypeError || error instanceof SyntaxError ? "Сервис входа временно недоступен. Попробуй позже." : error.message); }
  finally { busy = false; buttons.forEach(button => button.disabled = false); }
}

identity.addEventListener("submit", event => {
  event.preventDefault();
  const {email,firstName,lastName} = Object.fromEntries(new FormData(identity));
  request = profile.disabled ? {email,intent:"login"} : {email,intent:"register",profile:{firstName,lastName,username:"s" + crypto.randomUUID().replaceAll("-", "").slice(0,31)}};
  const revision = viewRevision;
  run(async () => {
    const next = await post("captcha/create", request);
    if (revision === viewRevision) showChallenge(next, "captcha");
  });
});
function challengePayload() {
  return {challengeId:challenge.challengeId,email:challenge.email};
}
verification.addEventListener("submit", event => {
  event.preventDefault();
  run(async () => {
    const revision = viewRevision;
    const result = await post(phase + "/verify", {...challengePayload(),code:code.value.trim()});
    if (revision !== viewRevision) return;
    if (result.mailChallenge) showChallenge(result.mailChallenge, "email");
    else if(result.mfa) second(result);
    else if(result.verified) finish();
  });
});
renew.addEventListener("click", () => run(async () => {
  const revision = viewRevision;
  const captchaPhase = phase === "captcha";
  const result = captchaPhase
    ? await post("captcha/create", request)
    : (await post("email/resend", challengePayload())).mailChallenge;
  if (revision === viewRevision) showChallenge(result, captchaPhase ? "captcha" : "email");
}));
document.querySelector("#edit").addEventListener("click", showIdentity);
window.addEventListener("hashchange", showIdentity);
google.addEventListener("click", () => run(async () => {
  const result = await post("oauth/google/start", {link:false});
  const destination = new URL(result.url);
  if (destination.origin !== "https://accounts.google.com") throw new Error("Не удалось открыть вход через Google.");
  sessionStorage.setItem("svoy-athlete-auth-flow", flow);
  location.assign(destination.href);
}));

const coach=document.body.dataset.app==="coach";
if(coach){
  document.querySelector("#auth-side-title").textContent="Помогайте людям тренироваться";
  document.querySelector("#auth-side-description").textContent="Создайте анкету, получайте заявки и управляйте своим расписанием.";
}
const factor=document.querySelector("#factor");
const proof=factor.elements.proof;
const options=document.querySelector("#options");
const number=document.querySelector("#number");
const pairing=document.querySelector("#pairing");
const dial=document.querySelector("#dial");
const picture=document.querySelector("#phone-image");
const digits=document.querySelector("#factor-digits");
const submit=factor.querySelector('[type="submit"]');
const restart=document.querySelector("#restart");
let state, step, phoneChallenge, setup;
const backButton=document.querySelector("#access-back");
backButton.onclick=()=>{
  if(busy)return;
  if(!factor.hidden)restart.click();
  else if(!verification.hidden)showIdentity();
  else location.hash="login";
};
function stage(n){
  const track=document.querySelector("#stages");
  const oauth=n===4&&location.hash==="#factor";
  const names=oauth?["Google","Защита"]:["Почта","Картинка","Письмо","Защита"];
  const active=oauth?2:n;
  backButton.disabled=!n;
  track.replaceChildren();
  if(!n)track.textContent=coach?"Тренерская":"Свой темп";
  else names.forEach((name,i)=>{
    const dot=document.createElement("span");
    dot.classList.toggle("passed",i+1<active);
    dot.textContent=i+1<active?"✓":String(i+1);
    dot.setAttribute("role","img");
    dot.setAttribute("aria-label",name+(i+1<active?", выполнено":i+1===active?", текущий этап":", впереди"));
    if(i+1===active)dot.setAttribute("aria-current","step");
    track.append(dot);
  });
  document.body.dataset.access=String(n);
  window.scrollTo(0,0);
}
// Keep native paste, deletion, OTP autofill and screen-reader semantics on one input.
function cells(field,length){
  let wrap=field.parentElement;
  if(!wrap.classList.contains("pin")){
    wrap=document.createElement("span");
    wrap.className="pin";
    field.before(wrap);
    wrap.append(field);
    field.addEventListener("input",()=>{
      field.value=field.value.replace(/\D/g,"").slice(0,field.maxLength);
      drawCells(field);
    });
    field.addEventListener("click",()=>field.setSelectionRange(field.value.length,field.value.length));
  }
  wrap.querySelectorAll("i").forEach(i=>i.remove());
  field.maxLength=field.minLength=length;
  field.pattern="[0-9]{"+length+"}";
  field.value="";
  for(let n=0;n<length;n++){
    const slot=document.createElement("i");
    slot.setAttribute("aria-hidden","true");
    wrap.append(slot);
  }
  drawCells(field);
}
function drawCells(field){
  field.removeAttribute("aria-invalid");
  field.parentElement.querySelectorAll("i").forEach((slot,i)=>{
    slot.textContent=field.value[i]||"";
    slot.classList.toggle("next",i===field.value.length);
  });
}
function finish(){
  sessionStorage.removeItem("svoy-athlete-auth-flow");
  location.replace("/auth/finish?state="+encodeURIComponent(flow));
}
function screen(name,title,hint,count=0){
  step=name;
  heading.textContent=title;
  const action={number:"Укажите номер и нажмите «Продолжить».",captcha:"Нажмите «Продолжить».",verify:"Нажмите «Подтвердить».",totp:"Нажмите «Подтвердить»."};
  description.textContent=[hint,action[name]].filter(Boolean).join(" ");
  message();
  options.replaceChildren();
  number.hidden=name!=="number";
  picture.hidden=name!=="captcha";
  pairing.hidden=true;
  pairing.querySelector("strong").textContent="";
  pairing.querySelector("img").removeAttribute("src");
  dial.hidden=name!=="callcheck";
  digits.hidden=proof.disabled=!count;
  factor.elements.phone.disabled=number.hidden;
  submit.hidden=name==="choose";
  restart.textContent=name==="choose"?"Начать заново":"К выбору способа";
  submit.textContent=name==="callcheck"?"Проверить звонок":name==="number"||name==="captcha"?"Продолжить":"Подтвердить";
  if(count){
    digits.firstElementChild.textContent=name==="captcha"?"Цифры с картинки":"Код подтверждения";
    cells(proof,count);
    proof.required=true;
    proof.autocomplete=name==="captcha"?"off":"one-time-code";
    proof.focus();
  }
}
function option(label,action){
  const button=document.createElement("button");
  button.type="button";
  button.textContent=label;
  button.onclick=()=>run(action);
  options.append(button);
}
function second(next){
  state=next;
  stage(4);
  identity.hidden=verification.hidden=modeLink.hidden=google.hidden=document.querySelector("#auth-modes").hidden=true;
  factor.hidden=false;
  screen("choose","Подтвердите вход",state.coach?"Для входа в кабинет тренера подтвердите телефон.":"Подтвердите телефон звонком или введите код из Google Authenticator.");
  if(state.totp) option("Google Authenticator",()=>state.phoneFirst?phoneScreen(true):authenticator());
  if(state.phone) option(state.masked?"Телефон "+state.masked:"По телефону",()=>phoneScreen(false));
  if(!state.totp) phoneScreen(false);
}
function phoneScreen(upgrade){
  setup=upgrade;
  screen("number","Проверка телефона",(upgrade?"Для подключения Authenticator сначала подтвердите номер. ":"")+
    (state.masked?"Введите привязанный номер "+state.masked+".":"После проверки этот номер будет привязан к аккаунту."));
  if(!state.totp)restart.textContent="Начать заново";
  factor.elements.phone.required=true;
}
async function authenticator(){
  const rev=viewRevision;
  const data=await post("factor/totp",{});
  if(rev!==viewRevision)return;
  screen("totp","Google Authenticator",data.secret?"Нажмите «+» в приложении и введите ключ вручную или отсканируйте QR-код. Затем введите код из приложения.":"Введите текущий код для «Свой темп».",6);
  if(data.secret){
    pairing.hidden=false;
    pairing.querySelector("strong").textContent=data.secret;
    pairing.querySelector("img").src="data:image/png;base64,"+data.qr;
  }
}
restart.onclick=()=>{
  if(step==="verify"||step==="captcha"||step==="callcheck"){phoneScreen(setup);return;}
  if(step==="choose"||step==="number"&&!state.totp){location.replace(location.pathname+location.search+"#login");showIdentity();}
  else second(state);
};
factor.onsubmit=event=>{
  event.preventDefault();
  run(async()=>{
    const rev=viewRevision;
    const path=step==="number"?"phone/captcha":step==="captcha"?"phone/send":step==="totp"?"factor/confirm":"phone/verify";
    const payload=step==="number"?{number:factor.elements.phone.value,callCheck:true,setup}
      :step==="totp"?{code:proof.value}:{challengeId:phoneChallenge,code:step==="callcheck"?"":proof.value};
    const data=await post(path,payload);
    if(rev!==viewRevision)return;
    if(data.verified)return finish();
    if(data.mfa){if(setup&&data.enroll&&!data.phoneFirst){state=data;return authenticator();}return second(data);}
    phoneChallenge=data.challengeId;
    if(data.image){
      screen("captcha","Проверка безопасности","Введите шесть цифр с картинки.",6);
      submit.textContent="Показать номер для звонка";
      picture.src="data:image/png;base64,"+data.image;
    }else if(data.method==="callcheck"){
      screen("callcheck","Подтвердите звонок","Позвоните на указанный номер со своего телефона, затем вернитесь и нажмите «Проверить звонок».");
      dial.href="tel:"+data.callPhone;
      dial.textContent=data.callPhone;
    }else{
      throw new Error("Не удалось получить номер для звонка. Попробуйте ещё раз.");
    }
  });
};
showIdentity();
if(location.hash==="#factor")run(async()=>second(await post("factor/state",{})));
