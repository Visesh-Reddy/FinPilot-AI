const $ = (selector) => document.querySelector(selector);
const month = $('#month');
const filter = $('#filter');
const transactionDialog = $('#transaction-dialog');
const transactionForm = $('#transaction-form');
const budgetDialog = $('#budget-dialog');
const budgetForm = $('#budget-form');
const generate = $('#generate');
const status = $('#status');
const formatter = new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', maximumFractionDigits: 2 });
const currency = (cents) => formatter.format(cents / 100);
const cents = (amount) => Math.round(Number(amount) * 100);
let ledger;
let revision = 0;

async function request(path, method = 'GET', values) {
  const options = { method };
  if (values) {
    options.headers = { 'Content-Type': 'application/x-www-form-urlencoded' };
    options.body = new URLSearchParams(values);
  }
  const response = await fetch('/api/' + path, options);
  const payload = await response.json();
  if (!response.ok) throw new Error(payload.error || 'The request failed.');
  return payload;
}

function selectedEntries() {
  return ledger.entries.filter((entry) => entry.date.startsWith(month.value + '-'));
}

function visibleEntries() {
  return selectedEntries().filter((entry) => !filter.value || entry.category === filter.value)
    .sort((a, b) => b.date.localeCompare(a.date) || a.note.localeCompare(b.note));
}

function render() {
  revision++;
  $('#summary').textContent = 'Generate a summary for the selected month.';
  const totals = new Map();
  for (const entry of selectedEntries()) {
    totals.set(entry.category, (totals.get(entry.category) || 0) + cents(entry.amount));
  }
  const income = totals.get('Income') || 0;
  totals.delete('Income');
  const spend = [...totals.values()].reduce((sum, value) => sum + value, 0);
  const budget = cents(ledger.budgets[month.value] || 0);
  $('#income').textContent = currency(income);
  $('#spending').textContent = currency(spend);
  $('#net').textContent = currency(income - spend);
  $('#net').classList.toggle('negative', spend > income);
  $('#budget').textContent = budget ? currency(budget) : 'No limit';
  const progress = $('#budget-progress');
  progress.hidden = !budget;
  progress.max = budget || 1;
  progress.value = spend;
  $('#budget-status').textContent = budget ? spend > budget
    ? currency(spend - budget) + ' over budget' : currency(budget - spend) + ' remaining' : '';
  $('#edit-budget').textContent = budget ? 'Edit budget' : 'Set budget';

  const list = $('#breakdown');
  list.replaceChildren();
  if (!spend) list.append(node('li', 'No expenses this month.'));
  for (const [category, value] of [...totals].sort((a, b) => b[1] - a[1])) {
    const line = node('div', '', 'category-line');
    line.append(node('span', category), node('strong', currency(value)));
    const bar = document.createElement('progress');
    bar.max = spend;
    bar.value = value;
    bar.setAttribute('aria-label', category + ' share of expenses');
    const item = document.createElement('li');
    item.append(line, bar);
    list.append(item);
  }
  renderRows();
}

function node(tag, value, className) {
  const element = document.createElement(tag);
  element.textContent = value;
  if (className) element.className = className;
  return element;
}

function renderRows() {
  const entries = visibleEntries();
  const rows = $('#rows');
  rows.replaceChildren();
  $('#empty').hidden = entries.length > 0;
  $('#export').disabled = !entries.length;
  for (const entry of entries) {
    const row = document.createElement('tr');
    const income = entry.category === 'Income';
    row.append(node('td', entry.date), node('td', entry.note), node('td', entry.category),
      node('td', (income ? '+' : '−') + currency(cents(entry.amount)), income ? 'positive' : ''));
    const actions = document.createElement('td');
    const edit = node('button', 'Edit', 'link');
    edit.setAttribute('aria-label', 'Edit ' + entry.note);
    edit.onclick = () => openTransaction(entry);
    const remove = node('button', 'Delete', 'link');
    remove.setAttribute('aria-label', 'Delete ' + entry.note);
    remove.onclick = async () => {
      if (!window.confirm('Delete this transaction?')) return;
      remove.disabled = true;
      try {
        await request('transactions', 'DELETE', { id: entry.id });
        await refresh('Transaction deleted.');
      } catch (error) {
        status.textContent = error.message;
      } finally {
        remove.disabled = false;
      }
    };
    actions.append(edit, remove);
    row.append(actions);
    rows.append(row);
  }
}

function openTransaction(entry) {
  transactionForm.reset();
  transactionForm.querySelector('.error').textContent = '';
  const fields = transactionForm.elements;
  fields.id.value = entry?.id || '';
  fields.category.value = entry?.category || 'Food';
  fields.note.value = entry?.note || '';
  fields.amount.value = entry?.amount ?? '';
  const now = new Date();
  const selectedDay = month.value + '-' + String(now.getDate()).padStart(2, '0');
  fields.date.value = entry?.date || selectedDay;
  if (!fields.date.value) fields.date.value = month.value + '-01';
  $('#transaction-title').textContent = entry ? 'Edit transaction' : 'Add transaction';
  transactionDialog.showModal();
}

async function refresh(message = '') {
  ledger = await request('ledger');
  render();
  status.textContent = message;
}

function bindForm(form, dialog, handler) {
  form.querySelector('.cancel').onclick = () => dialog.close();
  form.onsubmit = async (event) => {
    event.preventDefault();
    const button = event.submitter;
    button.disabled = true;
    const feedback = form.querySelector('.error');
    feedback.textContent = '';
    try {
      await handler(Object.fromEntries(new FormData(form)));
      dialog.close();
    } catch (error) {
      feedback.textContent = error.message;
    } finally {
      button.disabled = false;
    }
  };
}

function exportCsv() {
  const csvCell = (value) => '"' + String(value).replace(/"/g, '""') + '"';
  const safeNote = (value) => /^[\s]*[=+\-@]/u.test(value) ? "'" + value : value;
  const rows = visibleEntries().map((entry) =>
    [entry.date, safeNote(entry.note), entry.category, entry.amount].map(csvCell).join(','));
  const blob = new Blob(['Date,Description,Category,Amount (INR)\r\n' + rows.join('\r\n')], { type: 'text/csv' });
  const url = URL.createObjectURL(blob);
  const link = node('a', '');
  link.href = url;
  link.download = 'finpilot-' + month.value + '.csv';
  link.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

async function initialize() {
  ledger = await request('ledger');
  month.value = ledger.month;
  for (const category of ledger.categories) {
    filter.append(new Option(category, category));
    transactionForm.elements.category.append(new Option(category, category));
  }
  month.onchange = () => {
    if (!month.value) month.value = ledger.month;
    render();
  };
  filter.onchange = renderRows;
  $('#new-transaction').onclick = () => openTransaction();
  $('#export').onclick = exportCsv;
  $('#edit-budget').onclick = () => {
    budgetForm.elements.amount.value = ledger.budgets[month.value] ?? '';
    budgetForm.querySelector('.error').textContent = '';
    budgetDialog.showModal();
  };
  bindForm(transactionForm, transactionDialog, async (data) => {
    const saved = await request('transactions', 'POST', data);
    month.value = saved.date.slice(0, 7);
    filter.value = '';
    await refresh('Transaction saved.');
  });
  bindForm(budgetForm, budgetDialog, async (data) => {
    await request('budgets', 'POST', { month: month.value, amount: data.amount });
    await refresh('Budget saved.');
  });
  generate.onclick = async () => {
    const requestedRevision = revision;
    const summary = $('#summary');
    generate.disabled = true;
    summary.textContent = 'Preparing your summary…';
    try {
      const insight = await request('insights?month=' + encodeURIComponent(month.value));
      if (requestedRevision === revision) summary.textContent = insight.summary + '\n\nSource: ' + insight.source;
    } catch (error) {
      if (requestedRevision === revision) summary.textContent = error.message;
    } finally {
      generate.disabled = false;
    }
  };
  render();
}

initialize().catch((error) => { status.textContent = 'Could not load the dashboard. ' + error.message; });

