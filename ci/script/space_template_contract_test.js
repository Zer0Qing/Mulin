'use strict';

const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');
const assert = require('node:assert/strict');

const file = path.resolve(__dirname, '../../app/src/main/java/io/zer0/muse/ui/agentbot/WorkbenchSpacesTab.kt');
const source = fs.readFileSync(file, 'utf8');

function script(name) {
  return source.split('private fun ' + name + '(')[1].split('<script>')[1].split('</script>')[0]
    .replace('$dataJson', '{}')
    .replace('$emptyLabel', '"empty"')
    .replace('$' + '{jsString(start)}', '"start"')
    .replace('$pause', '"pause"')
    .replace('$rest', '"break"');
}

function element() {
  return {
    children: [], style: {}, attrs: {}, value: '',
    set innerHTML(value) { this.children = []; },
    setAttribute(name, value) { this.attrs[name] = value; },
    appendChild(child) { this.children.push(child); },
    addEventListener(name, listener) { this[name] = listener; },
  };
}

function mount(name, store) {
  let now = new Date(2026, 11, 7, 10).getTime();
  const nodes = {};
  const get = id => nodes[id] || (nodes[id] = element());
  const document = Object.assign(element(), {getElementById: get, createElement: element});
  const DateStub = class extends Date {
    constructor(...args) { super(...(args.length ? args : [now])); }
    static now() { return now; }
  };
  const muse = {
    getJSON: () => JSON.parse(JSON.stringify(store.value)),
    saveState(data) {
      if (store.fail) return false;
      store.value = JSON.parse(JSON.stringify(data));
      return true;
    },
    data: {onChange(fn) { store.refresh = fn; }},
  };
  let tick;
  vm.runInNewContext(script(name), {
    document, window: {muse}, Date: DateStub,
    setInterval(fn) { tick = fn; return 1; },
    clearInterval() { tick = null; },
  });
  return {get, document, advance(ms) { now += ms; if (tick) tick(); }};
}

{
  const store = {value: {habits: [{days: [false, true], name: 'read'}]}};
  let page = mount('habitTracker', store);
  const monday = () => page.get('habit-rows').children[0].children[1].children[0];
  monday().click();
  assert.deepEqual(store.value.habits[0].dates.sort(), ['2026-12-7', '2026-12-8']);
  page = mount('habitTracker', store);
  assert.equal(monday().attrs['aria-selected'], 'true');
  store.fail = true;
  monday().click();
  assert.equal(monday().attrs['aria-selected'], 'true');
  store.fail = false;
  monday().click();
  assert.deepEqual(store.value.habits[0].dates, ['2026-12-8']);
  monday().click();
  page.advance(7 * 86400000);
  assert.equal(monday().attrs['aria-selected'], 'false');
  monday().click();
  assert.equal(store.value.habits[0].dates.length, 3);
}

{
  const store = {value: {items: []}};
  let page = mount('todoList', store);
  const input = page.get('todo-input');
  input.value = 'first';
  page.get('todo-add').click();
  assert.equal(input.value, '');
  input.value = 'second';
  input.keydown({key: 'Enter', preventDefault() {}});
  assert.deepEqual(store.value.items.map(it => it.text), ['first', 'second']);
  const box = () => page.get('todo-items').children[0].children[0];
  box().checked = true;
  box().change();
  page = mount('todoList', store);
  assert.equal(box().checked, true);
  store.fail = true;
  box().checked = false;
  box().change();
  assert.equal(box().checked, true);
  page.get('todo-input').value = 'retry';
  page.get('todo-add').click();
  assert.equal(page.get('todo-input').value, 'retry');
  assert.equal(store.value.items.length, 2);
  store.fail = false;
  box().checked = false;
  box().change();
  assert.equal(store.value.items[0].done, false);
}

{
  const page = mount('focusTimer', {});
  const clock = () => page.get('focus-clock').textContent;
  const toggle = () => page.get('focus-start').click();
  toggle();
  page.advance(1500000);
  assert.equal(clock(), '05:00');
  assert.equal(page.get('focus-status').textContent, 'break');
  toggle();
  page.advance(120000);
  assert.equal(clock(), '05:00');
  toggle();
  page.advance(299000);
  assert.equal(clock(), '00:01');
  page.advance(1000);
  assert.equal(clock(), '25:00');
  toggle();
  page.advance(1620000);
  assert.equal(clock(), '03:00');
  page.get('focus-reset').click();
  assert.equal(clock(), '25:00');
  assert.equal(page.get('focus-status').textContent, '');
}
console.log('Space template contracts passed');

