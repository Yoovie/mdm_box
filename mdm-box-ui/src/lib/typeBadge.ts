export const typeBadgeClass = {
  enum: 'border-emerald-200 bg-emerald-50/70 text-emerald-800',
  structured: 'border-sky-200 bg-sky-50/70 text-sky-800',
  simple: 'border-slate-300 bg-slate-50/70 text-slate-700',
} as const

export function attributeTypeKind(dataType: string) {
  if (dataType === 'enum') return 'enum' as const
  if (dataType === 'composed') return 'structured' as const
  return 'simple' as const
}

export function typeBadgeClassFor(dataType: string) {
  return typeBadgeClass[attributeTypeKind(dataType)]
}
