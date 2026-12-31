import { useEffect, useState } from 'react'

export type Theme = 'system' | 'light' | 'dark'

const KEY = 'observatorio.theme'

export function useTheme() {
  const [theme, setTheme] = useState<Theme>(() => {
    const saved = localStorage.getItem(KEY)
    return saved === 'light' || saved === 'dark' ? saved : 'system'
  })
  const [systemDark, setSystemDark] = useState(() => matchMedia('(prefers-color-scheme: dark)').matches)
  useEffect(() => {
    const query = matchMedia('(prefers-color-scheme: dark)')
    const changed = () => setSystemDark(query.matches)
    query.addEventListener('change', changed)
    return () => query.removeEventListener('change', changed)
  }, [])
  const dark = theme === 'dark' || (theme === 'system' && systemDark)
  // Set during render so that the chart reads the new colours in its own effect.
  document.documentElement.dataset.theme = dark ? 'dark' : 'light'
  useEffect(() => localStorage.setItem(KEY, theme), [theme])
  return { theme, setTheme, dark }
}
