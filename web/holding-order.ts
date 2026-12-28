import Decimal from 'decimal.js'
import type { Amount, Position } from './api'

export const sortFields = {
  name: '标的名称', value: '持仓金额', rate: '收益率', pnl: '收益金额', date: '最近交易日期',
}
export type HoldingSort = { key: keyof typeof sortFields; ascending: boolean }
export type HoldingOrder = { sort: HoldingSort; pins: number[] }

export function parseOrder(raw: string | null): HoldingOrder {
  const fallback: HoldingOrder = { sort: { key: 'value', ascending: false }, pins: [] }
  if (!raw) return fallback
  try {
    const { sort, pins } = JSON.parse(raw)
    return {
      sort: typeof sort?.key === 'string' && Object.hasOwn(sortFields, sort.key) && typeof sort.ascending === 'boolean'
        ? sort : fallback.sort,
      pins: Array.isArray(pins) ? pins.filter(id => Number.isSafeInteger(id) && id > 0) : [],
    }
  } catch { return fallback }
}

export function latestTrade(accounts: Pick<Position, 'last_trade_date'>[]) {
  let latest: string | null = null
  for (const { last_trade_date: date } of accounts) {
    if (date && (!latest || date > latest)) latest = date
  }
  return latest
}

type Holding = {
  p: Pick<Position, 'product_id' | 'name' | 'code'>
  value: Amount; rate: Amount; pnl: Amount; date: string | null
}
const names = new Intl.Collator('zh-CN-u-co-pinyin', { sensitivity: 'base' })

export function compareHoldings(sort: HoldingSort, pinned: Set<number>, hidden: boolean) {
  const direction = sort.ascending ? 1 : -1
  return (a: Holding, b: Holding) => {
    const group = Number(pinned.has(b.p.product_id)) - Number(pinned.has(a.p.product_id))
    // Preserve the original neutral order within each group while amounts are hidden.
    if (group || hidden) return group
    if (sort.key !== 'name') {
      const x = a[sort.key], y = b[sort.key]
      if (x == null && y != null) return 1
      if (x != null && y == null) return -1
      if (x != null && y != null) {
        const result = sort.key === 'date' ? x.localeCompare(y) : new Decimal(x).comparedTo(y)
        if (result) return result * direction
      }
    }
    return names.compare(a.p.name, b.p.name) * (sort.key === 'name' ? direction : 1)
      || names.compare(a.p.code, b.p.code) || a.p.product_id - b.p.product_id
  }
}
