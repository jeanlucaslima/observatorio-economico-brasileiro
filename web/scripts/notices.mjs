// Writes build/notices.txt: NOTICE.txt, then the licence of every package this client is built from.
import { existsSync, mkdirSync, readdirSync, readFileSync, writeFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = dirname(dirname(fileURLToPath(import.meta.url)))
const manifest = (directory) => JSON.parse(readFileSync(join(directory, 'package.json'), 'utf8'))

/** Finds a package as Node does: in the node_modules of `from`, then of each directory above it. */
function locate(name, from) {
  for (let directory = from; ; directory = dirname(directory)) {
    const candidate = join(directory, 'node_modules', name)
    if (existsSync(join(candidate, 'package.json'))) return candidate
    if (directory === root) return null
  }
}

const found = new Map()
function collect(directory) {
  const { dependencies = {}, optionalDependencies = {} } = manifest(directory)
  for (const name of Object.keys(dependencies)) {
    const location = locate(name, directory)
    if (!location) {
      if (name in optionalDependencies) continue
      throw new Error(`${name} is not installed. Run npm ci first.`)
    }
    if (found.has(location)) continue
    found.set(location, manifest(location))
    collect(location)
  }
}
collect(root)

const MIT = readFileSync(join(root, 'node_modules/react/LICENSE'), 'utf8').replace(/^[^]*?(?=Permission is hereby granted)/, '')

function licence(directory, { license, author, repository }) {
  const files = readdirSync(directory).filter((f) => /^(licen[cs]e|copying|notice|third-?party-?notices)/i.test(f)).sort()
  if (files.length) return files.map((f) => readFileSync(join(directory, f), 'utf8').trim()).join('\n\n')
  // Two packages carry no licence file. Their package.json is all they say.
  if (license !== 'MIT') throw new Error(`No licence text in ${directory}, which declares ${license}`)
  const holder = typeof author === 'string' ? author : author?.name ?? repository?.url
  return `The package contains no licence file. Its package.json declares the MIT licence and names ${holder}.\n\n${MIT.trim()}`
}

const rule = '='.repeat(80)
const sections = [...found].map(([directory, m]) => [`${m.name} ${m.version}`, `${rule}\n${m.name} ${m.version} (${m.license})\n${rule}\n\n${licence(directory, m)}`])
sections.sort(([a], [b]) => a.localeCompare(b, 'en'))
mkdirSync(join(root, 'build'), { recursive: true })
writeFileSync(join(root, 'build/notices.txt'), [readFileSync(join(root, 'NOTICE.txt'), 'utf8').trim(), ...sections.map(([, text]) => text)].join('\n\n\n') + '\n')
console.log(`build/notices.txt: licences of ${sections.length} packages`)
