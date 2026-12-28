import assert from 'node:assert/strict'
import { execFileSync, spawn } from 'node:child_process'
import { mkdtemp, rm, writeFile } from 'node:fs/promises'
import { createServer } from 'node:net'
import { fileURLToPath } from 'node:url'
import { join } from 'node:path'
import { setTimeout as delay } from 'node:timers/promises'
import { runValuation, valuationAlerts } from './valuation.ts'
import Decimal from 'decimal.js'
import { normalizeDecimal, exactPattern } from './format.ts'
import { compareHoldings, latestTrade, parseOrder } from './holding-order.ts'

{
  const row = (product_id, name, value, date, code = 'A') => ({
    p: { product_id, name, code }, value, date, pnl: value, rate: value,
  })
  const rows = [
    row(1, '中国', null, null), row(2, '安信', '-0.01', '2026-04-09'),
    row(3, '百利', '2.00000000000000000000001', '2026-03-01'), row(4, '长城', '2', '2026-02-01'),
  ]
  const ids = (key, ascending, pins = [], hidden = false, input = rows) =>
    [...input].sort(compareHoldings({ key, ascending }, new Set(pins), hidden)).map(r => r.p.product_id)
  assert.deepEqual(ids('name', true), [2, 3, 4, 1])
  const tied = [row(7, 'alpha', '1', null, 'B'), row(6, 'Alpha', '1', null), row(5, 'ALPHA', '1', null)]
  assert.deepEqual(ids('name', false, [], false, tied), [5, 6, 7])
  assert.deepEqual(ids('value', false, [], false, tied), [5, 6, 7])
  for (const key of ['value', 'rate', 'pnl']) {
    assert.deepEqual(ids(key, false), [3, 4, 2, 1])
    assert.deepEqual(ids(key, true), [2, 4, 3, 1])
    assert.deepEqual(ids(key, false, [1, 2]), [2, 1, 3, 4])
    assert.deepEqual(ids(key, true, [1, 2], true), [1, 2, 3, 4])
  }
  assert.deepEqual(ids('date', false), [2, 3, 4, 1])
  assert.deepEqual(ids('date', true), [4, 3, 2, 1])
  assert.equal(latestTrade(rows.map(r => ({ last_trade_date: r.date }))), '2026-04-09')
  assert.equal(latestTrade([{}, { last_trade_date: null }]), null)
  assert.deepEqual(parseOrder('bad'), { sort: { key: 'value', ascending: false }, pins: [] })
  assert.deepEqual(parseOrder('{"pins":[null,2,-1,"3"],"sort":{"key":"constructor","ascending":true}}'),
    { sort: { key: 'value', ascending: false }, pins: [2] })
}

const precise = '123,456,789,012,345,678,901,234,567,890.123456789012345678901234'
assert.equal(normalizeDecimal(precise), precise.replaceAll(',', ''))
assert.equal(normalizeDecimal('-1，234，567.80'), '-1234567.80')
assert.equal(normalizeDecimal('1 234'), '1234')
for (const bad of ['12,34', '1 2', '1.234,56', '1,234 567', ',', precise + '5']) {
  assert.doesNotMatch(normalizeDecimal(bad), new RegExp('^' + exactPattern + '$'))
}
import { makeClient, ledgerPath, query } from './api.ts'

const backend = fileURLToPath(new URL('../backend/', import.meta.url))
const python = process.env.LEDGER_TEST_PYTHON ?? join(backend, process.platform === 'win32' ? '.venv/Scripts/python.exe' : '.venv/bin/python')
const temp = await mkdtemp(fileURLToPath(new URL('./.smoke-', import.meta.url)))
const env = { ...process.env, RELEASES_DIR: join(temp, 'releases'), MANUAL_VALUATION_MODE: 'inline', MANUAL_VALUATION_COOLDOWN_SECONDS: '30', PYTHONDONTWRITEBYTECODE: '1', DATABASE_URL: 'sqlite:///' + join(temp, 'ledger.db').replaceAll('\\', '/') }
const opts = { cwd: backend, env }
let service
let stopped
let logs = ''
async function freePort() {
  const server = createServer()
  await new Promise((resolve, reject) => server.once('error', reject).listen(0, '127.0.0.1', resolve))
  const { port } = server.address()
  await new Promise((resolve, reject) => server.close(error => error ? reject(error) : resolve()))
  return port
}
const eq = (actual, expected) => assert.ok(new Decimal(actual).eq(expected), `${actual} != ${expected}`)
const rejected = (result, status, message) => assert.rejects(result, e => e.status === status && (!message || e.message.includes(message)))

try {
  const port = await freePort()
  const origin = 'http://127.0.0.1:' + port
  const base = origin + '/api/v1'
  service = spawn(python, ['-c', `
import uvicorn
from ledger.main import app
app.state.valuation_runner = lambda sessions, ledger_id: (3, 1, 2, 0)
uvicorn.run(app, host="127.0.0.1", port=${port})
`], opts)
  stopped = new Promise(resolve => service.once('close', resolve))
  service.stdout.on('data', data => { logs += data })
  service.stderr.on('data', data => { logs += data })
  service.on('error', error => { logs += error.message })
  let ready = false
  for (let attempt = 0; attempt < 60; attempt++) {
    if (await fetch(origin + '/openapi.json').then(r => r.ok).catch(() => false)) { ready = true; break }
    if (service.exitCode !== null) break
    await delay(100)
  }
  assert.ok(ready, '临时 SQLite API 未启动')
  const bootstrap = () => JSON.parse(execFileSync(python, ['-m', 'ledger.worker', 'invite'], { ...opts, encoding: 'utf8' })).invite
  const anonymous = makeClient(undefined, undefined, base)
  const register = (username, invite) => anonymous.request('/auth/register', 'POST', { username, password: 'smoke1234', invite })
  const ownerAuth = await register('测试所有者', bootstrap())
  let invalidated = false
  await rejected(makeClient('invalid', () => { invalidated = true }, base).request('/ledgers'), 401)
  assert.equal(invalidated, true)
  const login = await anonymous.request('/auth/login', 'POST', { username: '测试所有者', password: 'smoke1234' })
  assert.equal(login.user_id, ownerAuth.user_id)
  const owner = makeClient(login.access_token, undefined, base)
  const releases = await owner.request('/app/releases')
  assert.equal(typeof releases.server_version, 'string')
  assert.ok(Array.isArray(releases.history))
  assert.deepEqual(releases.latest, releases.history[0] ?? null)
  const [{ id: defaultId }] = await owner.request('/ledgers')
  const ledger = await owner.request('/ledgers', 'POST', { name: '测试账本' })
  assert.notEqual(ledger.id, defaultId)
  const { grant, token } = await owner.request('/mcp/tokens', 'POST', {
    name: 'Hermes', ledger_ids: [ledger.id], scopes: ['portfolio:read'], expires_days: 30,
  })
  const assistant = makeClient(token, undefined, base)
  assert.deepEqual((await assistant.request('/mcp/query/list_ledgers', 'POST', {})).map(l => l.id), [ledger.id])
  await rejected(assistant.request('/mcp/query/list_trades', 'POST', { ledger_id: ledger.id }), 403)
  const [saved] = await owner.request('/mcp/tokens')
  assert.equal(saved.id, grant.id)
  assert.ok(saved.last_used_at && !saved.token && !saved.digest)
  assert.deepEqual((await owner.request('/mcp/logs')).map(l => [l.name, l.tool, l.status]),
    [['Hermes', 'list_trades', 403], ['Hermes', 'list_ledgers', 200]])
  await owner.request('/mcp/tokens/' + grant.id, 'DELETE')
  await rejected(assistant.request('/mcp/query/list_ledgers', 'POST', {}), 401)
  const path = ledgerPath(ledger.id)
  const primary = await owner.request(path + '/accounts', 'POST', { name: '股票与基金', platform: 'IBKR' })
  const secondary = await owner.request(path + '/accounts', 'POST', { name: '现金管理', platform: '支付宝' })
  const addProduct = (name, kind, code, market, currency) => owner.request(path + '/products', 'POST', { name, kind, code, market, currency })
  const stock = await addProduct('样本股票', 'us_stock', 'AAPL', 'NASDAQ', 'USD')
  const fund = await addProduct('样本基金', 'fund', '270002', 'FUND', 'CNY')
  const money = await addProduct('样本货基', 'money', '000198', 'FUND', 'CNY')
  const date = new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Shanghai', dateStyle: 'short' }).format(new Date())
  const record = (product, kind, values, account = primary) => ({
    account_id: account.id, product_id: product.id, date, kind, ...values,
  })
  const add = input => owner.request(path + '/trades?request_id=' + crypto.randomUUID(), 'POST', input)
  await add(record(stock, 'opening', { quantity: '2', amount: '20' }))
  await add(record(stock, 'buy', { quantity: '1', price: '14', fee: '1' }))
  const sellInput = record(stock, 'sell', { quantity: '1', price: '18', fee: '1' })
  const sale = await add(sellInput)
  eq(sale.realized, '7')
  await rejected(owner.request(path + '/trades/' + sale.id + query({ revision: sale.recorded_at }), 'PUT', { ...sellInput, quantity: '4' }), 422, '超过可用持仓')
  const corrected = await owner.request(path + '/trades/' + sale.id + query({ revision: sale.recorded_at }), 'PUT', { ...sellInput, price: '19' })
  eq(corrected.realized, '8')
  await add(record(stock, 'split', { ratio: '2' }))
  const stockSecond = await add(record(stock, 'buy', { quantity: '0.123456789012345678901234', price: '8' }, secondary))
  assert.equal(stockSecond.quantity, '0.123456789012345678901234')
  const dividend = await add(record(stock, 'dividend', { amount: '3', fee: '1' }))
  await add(record(fund, 'opening', { quantity: '10', price: '1' }))
  await add(record(fund, 'reinvest', { quantity: '2', amount: '3', fee: '1' }))
  await add(record(money, 'money_update', { balance: '100.25', income: '0.25', income_mode: 'cumulative' }, secondary))
  await add(record(money, 'money_update', { balance: '100.31', income: '0.06', income_mode: 'incremental' }, secondary))
  const report = await owner.request(path + '/portfolio')
  assert.equal(report.role, 'owner')
  assert.equal(report.totals.market_value_cny, null)
  eq(report.totals.known_market_value_cny, '100.31')
  const aapl = report.positions.find(p => p.product_id === stock.id)
  eq(aapl.quantity, '4.123456789012345678901234')
  eq(aapl.realized, '8')
  eq(aapl.dividends, '2')
  assert.equal(aapl.accounts.length, 2)
  assert.equal(aapl.accounts[0].valuation.status, 'pending_valuation')
  assert.equal(aapl.accounts[0].snapshot_ready, true)
  eq(aapl.accounts[0].lots[0].quantity, '2')
  eq(aapl.accounts[0].lots[0].unit_cost, '5')
  const fundPosition = report.positions.find(p => p.product_id === fund.id).accounts[0]
  eq(fundPosition.average_cost, '1')
  eq(fundPosition.reinvestments[0].quantity, '2')
  eq(report.positions.find(p => p.product_id === money.id).accounts[0].money_income, '0.31')
  await owner.request(path + '/trades/' + dividend.id + query({ revision: dividend.recorded_at }), 'DELETE')
  const filtered = await owner.request(path + '/trades' + query({ account_id: primary.id, kind: 'sell', start: date, end: date }))
  assert.deepEqual(filtered.map(row => row.id), [sale.id])
  eq(filtered[0].realized, '8')
  const invite = () => owner.request(path + '/invites', 'POST').then(value => value.invite)
  const guestAuth = await register('受邀成员', await invite())
  const guest = makeClient(guestAuth.access_token, undefined, base)
  assert.equal((await guest.request(path + '/portfolio')).role, 'viewer')
  assert.equal((await guest.request(path + '/accounts')).length, 2)
  await rejected(guest.request(path + '/valuations', 'POST'), 403)
  await rejected(owner.request('/family/valuations', 'POST'), 403)
  const job = await runValuation(owner, path, AbortSignal.timeout(10000))
  assert.equal(job.status, 'completed')
  assert.equal(job.missing_count, 2)
  await rejected(owner.request(path + '/valuations', 'POST'), 429, '秒')
  await rejected(guest.request(path + '/valuations/' + job.id), 403)
  const stale = { status: 'stale_fallback', business_date: date }
  const pending = { status: 'pending_valuation' }
  const positions = [
    { product_id: 1, currency: 'USD', accounts: [{ valuation: stale, fx: stale }] },
    { product_id: 2, currency: 'HKD', accounts: [{ valuation: stale, fx: pending }] },
  ]
  const { visible: alerts } = valuationAlerts(positions, '1:1', new Set())
  assert.equal(alerts[0].position.product_id, 2)
  assert.equal(alerts[1].reasons.size, 2)
  const dismissed = new Set(alerts.map(item => item.key))
  for (const scope of ['1:family', '1:10', '2:1']) {
    assert.equal(valuationAlerts(positions, scope, dismissed).visible.length, 2)
  }
  const changed = [
    { ...positions[0], accounts: [{ valuation: pending, fx: { ...stale, business_date: '2025-01-01' } }] },
    { ...positions[1], accounts: [{ valuation: { status: 'fresh' }, fx: { status: 'fresh' } }] },
    { ...positions[1], product_id: 3 },
  ]
  const after = valuationAlerts(changed, '1:1', dismissed)
  assert.deepEqual(after.visible.map(item => item.position.product_id), [3])
  assert.deepEqual(after.ignored.map(item => item.reasons.size), [2, 0])
  assert.equal(valuationAlerts([], '1:1', dismissed).ignored.length, 2)
  const history = await guest.request(path + '/trades' + query({ product_id: stock.id }))
  assert.deepEqual(history.map(t => t.kind), ['buy', 'split', 'sell', 'buy', 'opening'])
  assert.equal(history[0].quantity, stockSecond.quantity)
  assert.equal(history[2].currency, 'USD')
  eq(history[2].cash, '18')
  eq(history[2].fee, '1')
  assert.deepEqual(await guest.request(path + '/trades' + query({ product_id: fund.id, account_id: secondary.id })), [])
  const family = await guest.request('/family/portfolio')
  assert.equal(family.role, 'viewer')
  assert.equal(family.ledger_ids.filter(id => id === ledger.id).length, 1)
  eq(family.totals.known_market_value_cny, '100.31')
  const chartPath = '/products/' + stock.id + '/chart'
  const chart = await guest.request(path + chartPath)
  assert.equal(chart.product.split_adjusted, true)
  assert.equal(chart.accounts.length, 2)
  assert.equal(chart.points[0].price, null)
  assert.equal(chart.points[0].pnl_cny, null)
  assert.deepEqual(await guest.request('/family' + chartPath), { ...chart, ledger_ids: family.ledger_ids })
  const filteredChart = await guest.request(path + chartPath + query({ account_id: secondary.id }))
  assert.equal(filteredChart.points[0].quantity, stockSecond.quantity)
  assert.deepEqual(filteredChart.points[0].events.map(e => e.trade_id), [stockSecond.id])
  await rejected(owner.request(path + '/products/' + money.id + '/chart'), 422)
  const analysis = await guest.request(path + '/analysis?benchmark=3')
  assert.equal(analysis.days.length, 1)
  assert.equal((await guest.request('/family/analysis?benchmark=5')).days.length, 1)
  await Promise.all([
    rejected(guest.request(path + '/trades', 'POST', sellInput), 403),
    rejected(guest.request(path + '/trades/' + sale.id, 'PUT', sellInput), 403),
    rejected(guest.request(path + '/trades/' + sale.id, 'DELETE'), 403),
    rejected(guest.request(path + '/accounts', 'POST', { name: '越权', platform: '测试' }), 403),
    rejected(guest.request(path + '/invites', 'POST'), 403),
    rejected(guest.request(path + '/grants'), 403),
    rejected(guest.download(path + '/export/csv'), 403),
    rejected(guest.download(path + '/export/xlsx'), 403),
  ])
  const otherAuth = await register('已有用户', bootstrap())
  const other = makeClient(otherAuth.access_token, undefined, base)
  assert.equal((await other.request('/auth/redeem', 'POST', { invite: await invite() })).ledger_id, ledger.id)
  const grants = await owner.request(path + '/grants')
  assert.equal(grants.length, 2)
  await owner.request(path + '/grants/' + guestAuth.user_id, 'DELETE')
  await rejected(guest.request(path + chartPath), 403)
  await rejected(guest.request(path + '/portfolio'), 403)
  await rejected(guest.request(path + '/analysis'), 403)
  const exportFilter = query({ account_id: secondary.id, start: date, end: date })
  const csv = await owner.download(path + '/export/csv' + exportFilter)
  assert.equal(csv.filename, '交易.csv')
  const csvBytes = Buffer.from(await csv.blob.arrayBuffer())
  assert.deepEqual([...csvBytes.subarray(0, 3)], [239, 187, 191])
  const csvRows = csvBytes.toString('utf8').trim().split(/\r?\n/)
  assert.equal(csvRows.length, 4)
  assert.ok(csvRows.slice(1).every(row => row.split(',')[2] === String(secondary.id)))
  const excel = await owner.download(path + '/export/xlsx' + exportFilter)
  assert.equal(excel.filename, '维序 Vestio.xlsx')
  const xlsx = join(temp, 'ledger.xlsx')
  await writeFile(xlsx, Buffer.from(await excel.blob.arrayBuffer()))
  execFileSync(python, ['-c', 'from openpyxl import load_workbook; import sys; w = load_workbook(sys.argv[1], read_only=True); assert w.sheetnames == ["持仓", "交易"]; assert w["持仓"].max_row == 3; assert w["交易"].max_row == 4', xlsx], opts)
  assert.equal(stock.kind, 'us_stock')
  const hk = await addProduct('港股样本', 'hk_stock', '0700.HK', 'HKEX', 'HKD')
  assert.equal(hk.code, '00700')
  assert.equal((await owner.request('/fx' + query({ currency: 'HKD', day: date }))).status, 'pending_valuation')
  await add(record(hk, 'buy', { quantity: '2', price: '100.123', fee: '1' }))
  await add(record(hk, 'split', { ratio: '2' }))
  const hkReport = await owner.request(path + '/portfolio')
  assert.equal(hkReport.hkd_cny.status, 'pending_valuation')
  eq(hkReport.positions.find(p => p.product_id === hk.id).cost, '201.246')
  await add(record(fund, 'sell', { quantity: '12', price: '2' }))
  const afterSale = await owner.request(path + '/portfolio')
  assert.ok(!afterSale.positions.some(p => p.product_id === fund.id))
  eq(afterSale.closed_positions.find(p => p.product_id === fund.id).realized_cny, '12')
  const fundOnly = await owner.request(path + '/portfolio' + query({ product_id: fund.id }))
  eq(fundOnly.totals.realized_cny, '12')
  eq(fundOnly.totals.market_value_cny, '0')
  await owner.request('/auth/logout', 'POST')
  await rejected(owner.request('/ledgers'), 401)
  console.log('通过真实 SQLite API 冒烟：注册登录、MCP 令牌授权与撤销及访问记录、版本清单、手动估值与提示排序、七类交易、精确份额、FIFO、422 回滚、跨账户持仓、清仓分离及历史盈亏、单标的走势与账户筛选、家庭走势、货基拒绝、只读授权与撤销、CSV 与双工作表 Excel')
} catch (error) {
  console.error(logs)
  throw error
} finally {
  if (service) { service.kill(); await stopped }
  await rm(temp, { force: true, recursive: true, maxRetries: 3, retryDelay: 100 })
}
