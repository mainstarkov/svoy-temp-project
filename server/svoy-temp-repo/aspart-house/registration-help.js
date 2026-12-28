const form = document.querySelector('form');
const statusText = document.querySelector('#result');
const challengeId = new URLSearchParams(location.hash.slice(1)).get('challenge');

if (!/^[a-f0-9]{32}$/.test(challengeId || '')) {
  form.hidden = true;
  statusText.textContent = 'Ссылка неполная. Запросите новую ссылку у поддержки.';
}

form.addEventListener('submit', async event => {
  event.preventDefault();
  const button = form.querySelector('button');
  button.disabled = true;
  try {
    const code = new FormData(form).get('code');
    const response = await fetch('/api/auth/email/verify', {
      method: 'POST',
      headers: {'Content-Type': 'application/json'},
      body: JSON.stringify({challengeId, code})
    });
    const data = await response.json();
    if (!response.ok || !data.verified) throw new Error(data.error || 'Не удалось подтвердить почту.');
    history.replaceState(null, '', location.pathname);
    form.hidden = true;
    statusText.textContent = 'Почта подтверждена. Теперь можно войти в приложение.';
  } catch (error) {
    statusText.textContent = error.message;
  } finally {
    button.disabled = false;
  }
});
