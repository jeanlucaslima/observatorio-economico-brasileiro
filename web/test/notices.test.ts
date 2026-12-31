import { execFileSync } from 'node:child_process'
import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { expect, it } from 'vitest'

const path = (relative: string) => fileURLToPath(new URL(relative, import.meta.url))

it('writes the licence texts and copyright lines of what is bundled', () => {
  execFileSync(process.execPath, [path('../scripts/notices.mjs')])
  const text = readFileSync(path('../build/notices.txt'), 'utf8')
  for (const part of [
    'Copyright (c) 2025 TradingView, Inc.', 'TERMS AND CONDITIONS FOR USE, REPRODUCTION, AND DISTRIBUTION',
    'Copyright (c) Meta Platforms, Inc. and affiliates.', 'Permission is hereby granted, free of charge',
    'Copyright 2020 The Archivo Project Authors', 'SIL OPEN FONT LICENSE', 'Copyright (c) 2016 - present Microsoft Corporation',
    'Mozilla Public License',
  ]) expect(text).toContain(part)
  const { dependencies } = JSON.parse(readFileSync(path('../package.json'), 'utf8')) as { dependencies: Record<string, string> }
  for (const [name, version] of Object.entries(dependencies)) expect(text).toContain(`\n${name} ${version} (`)
})
