import type { LucideIcon } from 'lucide-react'
import {
  Activity,
  AlertCircle,
  AlertTriangle,
  ArrowLeftRight,
  ArrowLeft,
  BookOpen,
  ChevronRight,
  Wallet,
  Bell,
  Building2,
  CandlestickChart,
  ChartLine,
  Check,
  ChevronDown,
  Copy,
  Ellipsis,
  Eye,
  EyeOff,
  FileCheck2,
  FileSpreadsheet,
  FileUp,
  FolderPlus,
  History,
  Info,
  Landmark,
  Layers,
  LayoutGrid,
  PenLine,
  PieChart,
  Plus,
  RefreshCw,
  ShieldCheck,
  SlidersHorizontal,
  Table2,
  Users,
  X,
} from 'lucide-react'

export const iconRegistry = {
  overview: PieChart,
  back: ArrowLeft,
  book: BookOpen,
  next: ChevronRight,
  wallet: Wallet,
  analysis: ChartLine,
  verify: FileCheck2,
  history: History,
  funds: ArrowLeftRight,
  settings: SlidersHorizontal,
  more: Ellipsis,
  eye: Eye,
  eyeOff: EyeOff,
  shield: ShieldCheck,
  landmark: Landmark,
  users: Users,
  spreadsheet: FileSpreadsheet,
  activity: Activity,
  bell: Bell,
  plus: Plus,
  refresh: RefreshCw,
  layers: Layers,
  chevronDown: ChevronDown,
  check: Check,
  copy: Copy,
  penLine: PenLine,
  fileUp: FileUp,
  candlestick: CandlestickChart,
  building: Building2,
  folderPlus: FolderPlus,
  grid: LayoutGrid,
  table: Table2,
  close: X,
  info: Info,
  warn: AlertTriangle,
  error: AlertCircle,
} as const satisfies Record<string, LucideIcon>

export type IconName = keyof typeof iconRegistry

export type IconTier = 'xs' | 'sm' | 'md' | 'lg'

const tierSpec: Record<IconTier, { size: number; strokeWidth: number }> = {
  xs: { size: 14, strokeWidth: 1.9 },
  sm: { size: 16, strokeWidth: 1.8 },
  md: { size: 18, strokeWidth: 1.75 },
  lg: { size: 20, strokeWidth: 1.75 },
}

export function AppIcon({
  name,
  tier = 'sm',
  size,
  strokeWidth,
  className,
}: {
  name: IconName
  tier?: IconTier
  size?: number
  strokeWidth?: number
  className?: string
}) {
  const Component = iconRegistry[name]
  const spec = tierSpec[tier]
  return (
    <Component
      size={size ?? spec.size}
      strokeWidth={strokeWidth ?? spec.strokeWidth}
      className={'app-icon' + (className ? ' ' + className : '')}
      aria-hidden="true"
      focusable="false"
    />
  )
}

export function BrandMark({ compact = false, className }: { compact?: boolean; className?: string }) {
  const glyphSize = compact ? 15 : 22
  return (
    <span
      className={(compact ? 'brand-mark compact' : 'brand-mark') + (className ? ' ' + className : '')}
      aria-hidden="true"
    >
      <svg
        width={glyphSize}
        height={glyphSize}
        viewBox="0 0 24 24"
        fill="none"
        stroke="currentColor"
        strokeLinecap="round"
        strokeLinejoin="round"
      >
        <path d="M4.8 8.2 L10.6 18.4 L19.2 5.8" strokeWidth="2.25" />
        <path d="M15.0 5.8 H19.2 V10.0" strokeWidth="2.25" />
        <path d="M8.0 8.2 H11.8" strokeWidth="1.95" opacity="0.74" />
        <path d="M9.3 11.6 H12.1" strokeWidth="1.95" opacity="0.74" />
      </svg>
    </span>
  )
}
