const GUEST_BAG_KEY = 'mumo_bag_guest';
const BAG_TRANSFER_KEY = 'mumo_bag_transfer';
try { localStorage.removeItem('mumo_java_bag_v1'); } catch (e) { /* old shared bag, no longer used */ }

// Every signed-in customer has their own bag; guests have a temporary one.
function bagKey() {
  return window.MUMO_USER ? 'mumo_bag_user_' + window.MUMO_USER.id : GUEST_BAG_KEY;
}

function getBag() {
  try {
    return JSON.parse(localStorage.getItem(bagKey())) || [];
  } catch {
    return [];
  }
}

function saveBag(bag) {
  localStorage.setItem(bagKey(), JSON.stringify(bag));
  renderBag();
}

function updateCardPrice(productId) {
  const select = document.getElementById(`size-${productId}`);
  const priceTag = document.getElementById(`price-${productId}`);
  if (!select || !priceTag) return;
  const price = parseFloat(select.options[select.selectedIndex].dataset.price || 0);
  priceTag.innerHTML = `&#8369;${price.toFixed(2)}`;
}

function addCardToBag(productId, name, image) {
  const select = document.getElementById(`size-${productId}`);
  const size = select ? select.value : 'Regular';
  let price = 0;
  if (select && select.tagName === 'SELECT') price = parseFloat(select.options[select.selectedIndex].dataset.price || 0);
  else if (select) price = parseFloat(select.dataset.price || 0);

  const bag = getBag();
  const key = `${productId}__${size}`;
  const existing = bag.find(item => item.key === key);

  if (existing) {
    existing.qty += 1;
  } else {
    bag.push({ key, productId, name, size, price, image, qty: 1 });
  }
  saveBag(bag);
  openCartDrawer();
}

function changeItemQty(key, delta) {
  let bag = getBag();
  const item = bag.find(i => i.key === key);
  if (!item) return;
  item.qty += delta;
  if (item.qty <= 0) {
    bag = bag.filter(i => i.key !== key);
  }
  saveBag(bag);
}

function renderBag() {
  const bag = getBag();
  const countBadge = document.getElementById('headerBagCount');
  const listEl = document.getElementById('cartItemsList');
  const subEl = document.getElementById('bagSubtotal');
  const feeEl = document.getElementById('bagDeliveryFee');
  const totalEl = document.getElementById('bagGrandTotal');

  const totalQty = bag.reduce((sum, i) => sum + i.qty, 0);
  if (countBadge) countBadge.textContent = totalQty;

  const subtotal = bag.reduce((sum, i) => sum + i.price * i.qty, 0);
  const fulfillment = document.getElementById('chkFulfillment')?.value || 'Pickup';
  const grandTotal = subtotal;

  if (subEl) subEl.innerHTML = `&#8369;${subtotal.toFixed(2)}`;
  if (feeEl) feeEl.textContent = fulfillment === 'Delivery' ? 'Quoted by Lalamove' : 'Free';
  if (totalEl) totalEl.innerHTML = `&#8369;${grandTotal.toFixed(2)}`;

  if (!listEl) return;
  if (bag.length === 0) {
    listEl.innerHTML = `<p class="muted" style="text-align:center;padding:24px 0;">Your bag is empty. Add a drink or pastry from the menu!</p>`;
    return;
  }

  listEl.innerHTML = bag.map(item => `
    <div class="bag-item">
      <div class="bag-item-info">
        <strong>${escapeHtml(item.name)}</strong>
        <small>${escapeHtml(item.size)} &bull; &#8369;${item.price.toFixed(2)}</small>
      </div>
      <div class="bag-qty-controls">
        <button type="button" onclick="changeItemQty('${escapeHtml(item.key)}', -1)">-</button>
        <span>${item.qty}</span>
        <button type="button" onclick="changeItemQty('${escapeHtml(item.key)}', 1)">+</button>
      </div>
    </div>
  `).join('');
}

function openCartDrawer() {
  document.getElementById('cartDrawer')?.classList.add('open');
  document.getElementById('cartBackdrop')?.classList.remove('hidden');
}

function closeCartDrawer() {
  document.getElementById('cartDrawer')?.classList.remove('open');
  document.getElementById('cartBackdrop')?.classList.add('hidden');
}

function toggleDeliveryFields() {
  const val = document.getElementById('chkFulfillment').value;
  document.getElementById('pickupInfoBox').classList.toggle('hidden', val === 'Delivery');
  document.getElementById('deliveryAddressBox').classList.toggle('hidden', val !== 'Delivery');
  syncPaymentOptions();
  renderBag();
}

// Cash is only available for pickup; delivery orders must use online payment.
function syncPaymentOptions() {
  const fulfillment = document.getElementById('chkFulfillment');
  const payment = document.getElementById('chkPayment');
  if (!fulfillment || !payment) return;
  const delivery = fulfillment.value === 'Delivery';
  const cash = Array.from(payment.options).find(o => o.value === 'Cash');
  if (cash) cash.disabled = delivery;
  if (delivery) payment.value = 'GCash';
  const note = document.getElementById('onlinePayNote');
  if (note) note.classList.toggle('hidden', !delivery);
}

let menuScrollTimer = null;
function filterMenuCards() {
  const q = (document.getElementById('menuSearchInput')?.value || '').toLowerCase().trim();
  let firstMatch = null;
  document.querySelectorAll('.product-card').forEach(card => {
    const text = (card.dataset.name || '') + ' ' + (card.dataset.desc || '') + ' ' + (card.dataset.cat || '');
    const match = q === '' || text.includes(q);
    card.style.display = match ? '' : 'none';
    if (match && !firstMatch) firstMatch = card;
  });
  document.querySelectorAll('.category-block').forEach(block => {
    const any = Array.from(block.querySelectorAll('.product-card')).some(c => c.style.display !== 'none');
    block.style.display = any ? '' : 'none';
  });
  let note = document.getElementById('menuNoResults');
  if (!note) {
    note = document.createElement('p');
    note.id = 'menuNoResults';
    note.className = 'empty-state hidden';
    note.textContent = 'No menu items match your search.';
    const menu = document.getElementById('menu');
    if (menu) menu.appendChild(note);
  }
  note.classList.toggle('hidden', !(q !== '' && !firstMatch));
  clearTimeout(menuScrollTimer);
  if (q !== '') {
    menuScrollTimer = setTimeout(() => {
      const target = firstMatch || document.getElementById('menu');
      if (target) target.scrollIntoView({ behavior: 'smooth', block: 'start' });
    }, 350);
  }
}

function filterAdminRows() {
  const q = (document.getElementById('adminSearchInput')?.value || '').toLowerCase().trim();
  const rows = document.querySelectorAll('.admin-table tbody tr');
  let shown = 0;
  rows.forEach(row => {
    if (row.dataset.search === undefined) {
      const clone = row.cloneNode(true);
      clone.querySelectorAll('select, button').forEach(el => el.remove());
      row.dataset.search = clone.textContent.toLowerCase().replace(/\s+/g, ' ');
    }
    const match = q === '' || row.dataset.search.includes(q);
    row.style.display = match ? '' : 'none';
    if (match) shown++;
  });
  let note = document.getElementById('adminNoResults');
  if (!note && rows.length) {
    note = document.createElement('p');
    note.id = 'adminNoResults';
    note.className = 'empty-state hidden';
    note.textContent = 'No results match your search.';
    document.querySelector('.table-wrap').after(note);
  }
  if (note) note.classList.toggle('hidden', !(q !== '' && shown === 0));
}

// ---------- Phone numbers (+63 and exactly 10 digits) ----------
function digitsOnly(input) {
  // digits only, and the number must start with 9 (a leading 0 is removed)
  input.value = input.value.replace(/\D/g, '').replace(/^[^9]+/, '').slice(0, 10);
}

function localPhone(value) {
  let d = String(value || '').replace(/\D/g, '');
  if (d.length === 12 && d.startsWith('63')) d = d.slice(2);
  else if (d.length === 11 && d.startsWith('0')) d = d.slice(1);
  return d.length === 10 && d.startsWith('9') ? d : '';
}

// Returns "+63XXXXXXXXXX", or null (and shows a message) if the number is not exactly 10 digits.
function readPhone(inputId, alertId) {
  const digits = (document.getElementById(inputId).value || '').replace(/\D/g, '');
  if (!/^9\d{9}$/.test(digits)) {
    const msg = 'Mobile number must be exactly 10 digits and start with 9 (for example 9171234567).';
    if (alertId && document.getElementById(alertId)) showAlert(alertId, msg);
    else alert(msg);
    document.getElementById(inputId).focus();
    return null;
  }
  return '+63' + digits;
}

async function placeOrder() {
  const bag = getBag();
  if (bag.length === 0) {
    alert('Your bag is empty.');
    return;
  }
  if (!window.MUMO_USER) {
    if (confirm('You need an account to place an order.\n\nYour bag will be saved. Create an account now?')) {
      window.location.href = '/register';
    }
    return;
  }
  const phone = readPhone('chkPhone');
  if (!phone) return;
  const subtotal = bag.reduce((sum, i) => sum + i.price * i.qty, 0);
  const params = new URLSearchParams({
    customer: document.getElementById('chkName').value,
    phone: phone,
    fulfillment: document.getElementById('chkFulfillment').value,
    address: document.getElementById('chkAddress').value,
    payment: document.getElementById('chkPayment').value,
    subtotal: subtotal.toFixed(2),
    items: JSON.stringify(bag)
  });

  const res = await fetch('/api/order', { method: 'POST', body: params });
  const data = await res.json();
  if (!data.ok) {
    alert(data.error || 'Could not place order.');
    return;
  }

  localStorage.removeItem(bagKey());
  renderBag();
  closeCartDrawer();
  showReceiptModal(data.order);
}

function openReceiptFromData(btn) {
  const order = JSON.parse(btn.dataset.order);
  showReceiptModal(order);
}

function showReceiptModal(order) {
  const itemsHtml = (order.items || []).map(i => `
    <div class="receipt-row">
      <span>${i.qty}x ${escapeHtml(i.name)} (${escapeHtml(i.size)})</span>
      <span>&#8369;${(i.price * i.qty).toFixed(2)}</span>
    </div>
  `).join('');

  document.getElementById('receiptBody').innerHTML = `
    <div class="receipt-head">
      <strong>${escapeHtml(order.code)}</strong>
      <span class="status-pill">${escapeHtml(order.status)}</span>
    </div>
    <p class="muted">${escapeHtml(order.date || '')}</p>
    <hr>
    <p><strong>Customer:</strong> ${escapeHtml(order.customer)} (${escapeHtml(order.phone)})</p>
    <p><strong>Fulfillment:</strong> ${escapeHtml(order.fulfillment)}</p>
    <p><strong>Location:</strong> ${escapeHtml(order.address)}</p>
    <p><strong>Payment:</strong> ${escapeHtml(order.payment)} ${order.ref ? `(Ref: ${escapeHtml(order.ref)})` : ''}</p>
    <hr>
    ${itemsHtml}
    <hr>
    <div class="receipt-row"><span>Subtotal</span><span>&#8369;${Number(order.subtotal).toFixed(2)}</span></div>
    <div class="receipt-row"><span>Delivery Fee</span><span>${order.fulfillment === 'Delivery' ? 'Quoted by Lalamove' : 'Free'}</span></div>
    <div class="receipt-row grand-total"><span>Total</span><span>&#8369;${Number(order.total).toFixed(2)}</span></div>
    ${order.fulfillment === 'Delivery' ? '<p class="muted small">Lalamove\'s delivery charge is not included. It will be quoted based on your location and distance.</p>' : ''}
  `;
  document.getElementById('receiptModal').classList.remove('hidden');
}

function closeReceiptModal() {
  document.getElementById('receiptModal').classList.add('hidden');
  if (window.location.pathname === '/orders') {
    window.location.reload();
  }
}

async function submitLogin(e) {
  e.preventDefault();
  const params = new URLSearchParams({
    email: document.getElementById('loginEmail').value,
    password: document.getElementById('loginPassword').value
  });
  const res = await fetch('/api/login', { method: 'POST', body: params });
  const data = await res.json();
  if (data.ok) {
    try { localStorage.removeItem(GUEST_BAG_KEY); } catch (e) { /* ignore */ }
    window.location.href = data.isAdmin ? '/admin' : '/';
  } else showAlert('authAlert', data.error || 'Login failed.');
}

// ---------- Google check on the registration page ----------
let googleCredential = '';

function decodeGoogleToken(token) {
  const part = token.split('.')[1].replace(/-/g, '+').replace(/_/g, '/');
  const json = decodeURIComponent(atob(part).split('').map(c => '%' + ('00' + c.charCodeAt(0).toString(16)).slice(-2)).join(''));
  return JSON.parse(json);
}

function onGoogleSignIn(response) {
  const status = document.getElementById('googleStatus');
  try {
    const info = decodeGoogleToken(response.credential);
    googleCredential = response.credential;
    const email = document.getElementById('regEmail');
    email.value = info.email || '';
    email.removeAttribute('onfocus');
    email.setAttribute('readonly', 'readonly');
    const name = document.getElementById('regName');
    if (!name.value && info.name) name.value = info.name;
    if (status) { status.className = 'google-status ok'; status.textContent = 'Verified with Google: ' + info.email; }
  } catch (err) {
    googleCredential = '';
    if (status) { status.className = 'google-status bad'; status.textContent = 'Could not read the Google sign-in. Please try again.'; }
  }
}

function initGoogleRegister() {
  const box = document.getElementById('googleBox');
  if (!box) return;
  const status = document.getElementById('googleStatus');
  const script = document.createElement('script');
  script.src = 'https://accounts.google.com/gsi/client';
  script.async = true;
  script.onload = () => {
    google.accounts.id.initialize({ client_id: box.dataset.clientId, callback: onGoogleSignIn });
    google.accounts.id.renderButton(document.getElementById('googleButton'), { theme: 'outline', size: 'large', text: 'signup_with', shape: 'rectangular' });
  };
  script.onerror = () => { if (status) { status.className = 'google-status bad'; status.textContent = 'Could not load Google. Check your internet connection and refresh.'; } };
  document.head.appendChild(script);
}
initGoogleRegister();

async function submitRegister(e) {
  e.preventDefault();
  const phone = readPhone('regPhone', 'authAlert');
  if (!phone) return;
  const googleBox = document.getElementById('googleBox');
  if (googleBox && !googleCredential) {
    showAlert('authAlert', 'Please verify your Google account first (Step 1).');
    return;
  }
  const params = new URLSearchParams({
    name: document.getElementById('regName').value,
    email: document.getElementById('regEmail').value,
    phone: phone,
    address: document.getElementById('regAddress').value,
    password: document.getElementById('regPassword').value
  });
  if (googleCredential) params.set('google_credential', googleCredential);
  const res = await fetch('/api/register', { method: 'POST', body: params });
  const data = await res.json();
  if (data.ok) {
    try {
      const guestBag = localStorage.getItem(GUEST_BAG_KEY);
      if (guestBag) localStorage.setItem(BAG_TRANSFER_KEY, guestBag);
      localStorage.removeItem(GUEST_BAG_KEY);
    } catch (e) { /* ignore */ }
    window.location.href = '/';
  } else showAlert('authAlert', data.error || 'Registration failed.');
}

async function logoutUser() {
  await fetch('/api/logout', { method: 'POST' });
  window.location.href = '/';
}

async function updateOrderStatus(id) {
  const status = document.getElementById(`status-sel-${id}`).value;
  const params = new URLSearchParams({ id, status });
  const res = await fetch('/api/admin/status', { method: 'POST', body: params });
  const data = await res.json();
  if (data.ok) window.location.reload();
  else alert('Failed to update status.');
}

async function deleteOrder(id) {
  if (!confirm('Delete this order permanently?')) return;
  const params = new URLSearchParams({ id });
  const res = await fetch('/api/admin/delete', { method: 'POST', body: params });
  const data = await res.json();
  if (data.ok) window.location.reload();
  else alert('Failed to delete order.');
}

async function submitProfileUpdate(e) {
  e.preventDefault();
  const phone = readPhone('profPhone', 'profileAlert');
  if (!phone) return;
  const params = new URLSearchParams({
    name: document.getElementById('profName').value,
    phone: phone,
    address: document.getElementById('profAddress').value,
    newPassword: document.getElementById('profNewPass').value
  });
  const res = await fetch('/api/profile', { method: 'POST', body: params });
  const data = await res.json();
  if (data.ok) showAlert('profileAlert', 'Profile updated successfully!', true);
  else showAlert('profileAlert', data.error || 'Update failed.');
}

function showAlert(id, msg, success = false) {
  const el = document.getElementById(id);
  if (!el) return;
  el.textContent = msg;
  el.className = `alert ${success ? 'alert-success' : 'alert-error'}`;
  el.classList.remove('hidden');
}

function escapeHtml(str) {
  return String(str || '').replace(/[&<>"']/g, m => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[m]));
}

// ---------- Admin: products ----------
function addOptionRow() {
  const box = document.getElementById('optionRows');
  if (!box) return;
  const row = document.createElement('div');
  row.className = 'option-row';
  row.innerHTML = "<input class='opt-label' placeholder='Option (e.g. Regular, Hot 12oz)' maxlength='40'>"
    + "<input class='opt-price' type='number' min='0.01' step='0.01' placeholder='Price'>"
    + "<button type='button' class='btn btn-small btn-light' onclick='removeOptionRow(this)' aria-label='Remove option'>&times;</button>";
  box.appendChild(row);
}

function removeOptionRow(btn) {
  const box = document.getElementById('optionRows');
  if (box && box.children.length <= 1) {
    showAlert('productAlert', 'A product needs at least one option and price.');
    return;
  }
  btn.closest('.option-row').remove();
}

// Shrinks a photo to at most 900 px and saves it as JPEG, so uploads stay small and fast.
function resizeImageToJpegBase64(file, maxSide = 900, quality = 0.85) {
  return new Promise((resolve, reject) => {
    const url = URL.createObjectURL(file);
    const img = new Image();
    img.onload = () => {
      const scale = Math.min(1, maxSide / Math.max(img.width, img.height));
      const w = Math.max(1, Math.round(img.width * scale));
      const h = Math.max(1, Math.round(img.height * scale));
      const canvas = document.createElement('canvas');
      canvas.width = w;
      canvas.height = h;
      const ctx = canvas.getContext('2d');
      ctx.fillStyle = '#ffffff';
      ctx.fillRect(0, 0, w, h);
      ctx.drawImage(img, 0, 0, w, h);
      URL.revokeObjectURL(url);
      resolve(canvas.toDataURL('image/jpeg', quality).split(',')[1] || '');
    };
    img.onerror = () => {
      URL.revokeObjectURL(url);
      reject(new Error('Could not read that image. Try a PNG or JPG file.'));
    };
    img.src = url;
  });
}

function readFileAsBase64(file) {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(String(reader.result).split(',')[1] || '');
    reader.onerror = () => reject(new Error('Could not read the photo.'));
    reader.readAsDataURL(file);
  });
}

// Reads the product form (used by both Add and Edit). Returns URLSearchParams, or null after showing an error.
async function buildProductParams() {
  const options = [];
  for (const row of document.querySelectorAll('#optionRows .option-row')) {
    const label = row.querySelector('.opt-label').value.trim();
    const price = parseFloat(row.querySelector('.opt-price').value);
    if (!label && isNaN(price)) continue;
    if (!label || isNaN(price) || price <= 0) {
      showAlert('productAlert', 'Every option needs a name and a price above 0.');
      return null;
    }
    options.push({ label, price });
  }
  if (options.length === 0) {
    showAlert('productAlert', 'Add at least one option with a price.');
    return null;
  }
  const params = new URLSearchParams({
    category: document.getElementById('prodCategory').value.trim(),
    name: document.getElementById('prodName').value.trim(),
    description: document.getElementById('prodDesc').value.trim(),
    options: JSON.stringify(options),
    bestSeller: document.getElementById('prodBest')?.checked ? '1' : '0'
  });
  const file = document.getElementById('prodImage').files[0];
  if (file) {
    if (file.size > 15 * 1024 * 1024) {
      showAlert('productAlert', 'Photo must be 15 MB or smaller.');
      return null;
    }
    try {
      params.set('imageData', await resizeImageToJpegBase64(file));
      params.set('imageName', 'photo.jpg');
    } catch (err) {
      showAlert('productAlert', err.message);
      return null;
    }
  }
  return params;
}

async function submitAddProduct(e) {
  e.preventDefault();
  const params = await buildProductParams();
  if (!params) return;
  const res = await fetch('/api/admin/product/add', { method: 'POST', body: params });
  const data = await res.json();
  if (data.ok) window.location.reload();
  else showAlert('productAlert', data.error || 'Could not add the product.');
}

async function submitEditProduct(e) {
  e.preventDefault();
  const params = await buildProductParams();
  if (!params) return;
  params.set('id', document.getElementById('prodId').value);
  if (document.getElementById('prodRemoveImage')?.checked) params.set('removeImage', '1');
  const res = await fetch('/api/admin/product/update', { method: 'POST', body: params });
  const data = await res.json();
  if (data.ok) window.location.href = '/admin/products';
  else showAlert('productAlert', data.error || 'Could not save the changes.');
}

async function importMenu() {
  const file = document.getElementById('menuFile')?.files[0];
  if (!file) { showAlert('productAlert', 'Choose a menu file first.'); return; }
  const text = await file.text();
  const res = await fetch('/api/admin/product/import', { method: 'POST', body: new URLSearchParams({ data: text }) });
  const data = await res.json();
  if (data.ok) {
    alert('Menu loaded. Added: ' + data.added + ', already there: ' + data.skipped + ', invalid lines: ' + data.invalid + '.');
    window.location.reload();
  } else showAlert('productAlert', data.error || 'Could not load the menu file.');
}

async function deleteProduct(id, name) {
  if (!confirm('Delete "' + name + '" from the menu?')) return;
  const res = await fetch('/api/admin/product/delete', { method: 'POST', body: new URLSearchParams({ id }) });
  const data = await res.json();
  if (data.ok) window.location.reload();
  else alert(data.error || 'Failed to delete the product.');
}

// ---------- Customer: live order status ----------
async function refreshMyOrderStatuses() {
  const cards = document.querySelectorAll('.order-card[data-oid]');
  if (!cards.length) return;
  try {
    const res = await fetch('/api/order-status', { cache: 'no-store' });
    if (!res.ok) return;
    const data = await res.json();
    if (!data.ok) return;
    const byId = {};
    data.orders.forEach(o => { byId[o.id] = o.status; });
    cards.forEach(card => {
      const status = byId[card.dataset.oid];
      const pill = card.querySelector('.status');
      if (status && pill && pill.textContent !== status) pill.textContent = status;
    });
  } catch (err) { /* ignore a failed poll, try again next time */ }
}
setInterval(refreshMyOrderStatuses, 5000);

// Prefill checkout fields when user is logged in
document.addEventListener('DOMContentLoaded', () => {
if (window.MUMO_USER) {
try {
  const moved = localStorage.getItem(BAG_TRANSFER_KEY);
  if (moved) {
    localStorage.removeItem(BAG_TRANSFER_KEY);
    if (!window.MUMO_USER.isAdmin && getBag().length === 0) localStorage.setItem(bagKey(), moved);
  }
} catch (e) { /* ignore */ }
const n = document.getElementById('chkName');
const p = document.getElementById('chkPhone');
const a = document.getElementById('chkAddress');
if (n && !n.value) n.value = window.MUMO_USER.name || '';
if (p && !p.value) p.value = localPhone(window.MUMO_USER.phone);
if (a && !a.value) a.value = window.MUMO_USER.address || '';
}
renderBag();
});