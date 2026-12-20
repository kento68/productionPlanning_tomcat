/* 既存日報と同様に担当者選択とPINを使用する。最終照合はLogin Servletで行う。 */
(() => {
  const form = document.getElementById('loginForm');
  if (!form) return;
  const pin = form.elements.pass;
  // ------------------------------------------------------------
  // 処理概要：ﾛｸﾞｲﾝ入力値を送信前に正規化する
  // 目的　　：全角数字や前後ｽﾍﾟｰｽによる認証ｴﾗｰを防止する
  // 処理内容：半角変換・前後空白除去を行い、通常ﾕｰｻﾞｰのPINを3～4桁に制限する
  // ------------------------------------------------------------
  pin.addEventListener('input', () => pin.setCustomValidity(''));
  pin.addEventListener('change', () => { pin.value = normalize(pin.value); });
  form.elements.name.addEventListener('change', () => pin.setCustomValidity(''));
  form.addEventListener('submit', event => {
    pin.value = normalize(pin.value);
    if (form.elements.name.value !== 'shared' && !/^[0-9]{3,4}$/.test(pin.value)) {
      event.preventDefault();
      pin.setCustomValidity('3～4桁の数字でPINを入力してください。');
      pin.reportValidity();
    }
  });
})();
