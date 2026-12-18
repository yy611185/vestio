import Decimal from 'decimal.js'
import type { Amount, AssetKind, Quote, TradeKind } from './api'

export const Exact = Decimal.clone({ precision: 180 })
export const assetLabels: Record<AssetKind, string> = { us_stock: '美股', hk_stock: '港股', fund: '普通公募', qdii: 'QDII', money: '货币基金' }
export const tradeLabels: Record<TradeKind, string> = {
  opening: '期初持仓', buy: '买入', sell: '卖出', dividend: '现金分红', reinvest: '分红再投', split: '拆股', money_update: '货基余额更新',
}
export const costLabels: Record<AssetKind, string> = { us_stock: 'FIFO 先进先出', hk_stock: 'FIFO 先进先出', fund: '加权平均成本', qdii: '加权平均成本', money: '手填余额与收益' }
export const statusLabels: Record<string, string> = { fresh: '可用', stale_fallback: '沿用前值', pending_valuation: '待估值', identity: '原币无需换算' }
export const sessionLabels: Record<string, string> = { premarket: '盘前', afterhours: '盘后', regular_close: '常规收盘', daily_reference: '日参考', overnight: '隔夜', nav: '正式净值', money_yield: '公开收益', regular: '常规交易', pre: '盘前', after: '盘后', manual: '手工', reference: '参考汇率' }
export const sourceLabel = (quote: Quote) => quote.source === 'manual' ? '手填余额' : (quote.source || '—') + (quote.split_factor ? '（已按拆股调整）' : '')
export function sign(value: Amount, precision?: number) {
  if (value == null) return 0
  const amount = new Exact(value)
  if (precision != null) {
    const rounded = amount.toDecimalPlaces(precision, Decimal.ROUND_HALF_UP)
    return rounded.comparedTo(0)
  }
  return amount.comparedTo(0)
}
export function numberText(value: Amount | undefined, hidden: boolean, precision?: number, prefix = '', signed = false) {
  if (value == null) return '—'
  if (hidden) return '****'
  const amount = new Exact(value)
  const rounded = precision == null ? amount : amount.toDecimalPlaces(precision, Decimal.ROUND_HALF_UP)
  const magnitude = rounded.abs()
  const decimal = precision == null ? magnitude.toFixed() : magnitude.toFixed(precision)
  const [integer, fractional] = decimal.split('.')
  const signText = rounded.lt(0) ? '-' : signed && rounded.gt(0) ? '+' : ''
  return signText + prefix + integer.replace(/\B(?=(\d{3})+(?!\d))/g, ',') + (fractional ? '.' + fractional : '')
}
export const money = (value: Amount | undefined, hidden: boolean, currency = 'CNY', signed = false, precision = 2) =>
  numberText(value, hidden, precision, currency === 'USD' ? '$' : currency === 'HKD' ? 'HK$' : '¥', signed)
export const today = () => new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Shanghai', dateStyle: 'short' }).format(new Date())
export const errorText = (error: unknown) => error instanceof Error && error.message !== 'Failed to fetch' ? error.message : '无法连接服务，请检查网络后重试'
export const exactPattern = '-?[0-9]{1,30}([.][0-9]{1,24})?'
const groupedDecimal = /^-?[0-9]{1,3}([,， ])[0-9]{3}(?:\1[0-9]{3})*(?:\.[0-9]+)?$/
export function normalizeDecimal(value: string) {
  const raw = value.trim()
  const match = groupedDecimal.exec(raw)
  return match ? raw.replaceAll(match[1], '') : raw
}
export const passwordChecks = (password: string) => {
  const trimmed = password.trim()
  return {
    length: trimmed.length >= 8 && trimmed.length <= 128,
    lower: /[a-z]/.test(trimmed),
    digit: /[0-9]/.test(trimmed),
  }
}
export function newRequestId(): string {
  const c = globalThis.crypto
  if (c && typeof c.randomUUID === 'function') return c.randomUUID()
  const bytes = new Uint8Array(16)
  if (c && typeof c.getRandomValues === 'function') {
    c.getRandomValues(bytes)
  } else {
    for (let i = 0; i < 16; i++) bytes[i] = Math.floor(Math.random() * 256)
  }
  bytes[6] = (bytes[6] & 0x0f) | 0x40
  bytes[8] = (bytes[8] & 0x3f) | 0x80
  const hex = Array.from(bytes, b => b.toString(16).padStart(2, '0')).join('')
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`
}
export function localTimestamp(raw?: string | null): string {
  if (!raw) return '—'
  if (/^\d{4}-\d{2}-\d{2}$/.test(raw)) return raw
  const parsed = new Date(raw)
  if (Number.isNaN(parsed.getTime())) return raw
  return parsed.toLocaleString('zh-CN', { hour12: false, year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit' })
}
