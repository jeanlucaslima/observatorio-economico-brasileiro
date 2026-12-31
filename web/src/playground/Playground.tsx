import 'graphiql/setup-workers/vite'
import 'graphiql/style.css'
import './playground.css'
import { useGraphiQL, useGraphiQLActions, type GraphiQLPlugin } from '@graphiql/react'
import { createTransport } from '@graphiql/toolkit'
import { DEFAULT_PLUGINS, GraphiQL } from 'graphiql'
import { OPERATIONS, type Operation } from './examples'

// Our server answers in one piece, and only then is an answer a promise.
const http = createTransport({ url: '/graphql', method: 'POST', supportedMethods: ['POST'], enableIncrementalDelivery: false })

/** GraphiQL reports a connection error for any answer with GraphQL errors. Those errors are in the answer itself. */
const transport: typeof http = {
  ...http,
  send: (request) => {
    const sent = http.send(request)
    if (!(sent instanceof Promise)) return sent
    return sent.then((answer) => (answer.status === undefined ? answer : { ...answer, ok: answer.status >= 200 && answer.status < 300 }))
  },
}

const examples: GraphiQLPlugin = {
  title: 'Examples',
  icon: () => (
    <svg viewBox="0 0 16 16" fill="none" stroke="currentColor" strokeWidth="1.5" aria-hidden><path d="M3 2.5h10v11H3zM5.5 6h5M5.5 8.5h5M5.5 11h3" /></svg>
  ),
  content: Examples,
}

function Examples() {
  const { addTab } = useGraphiQLActions()
  const queryEditor = useGraphiQL((state) => state.queryEditor)
  const variableEditor = useGraphiQL((state) => state.variableEditor)
  // GraphiQL runs what its editors hold, and their contents also become the values of the tab.
  const open = ({ query, variables }: Operation) => {
    addTab()
    queryEditor?.setValue(query)
    variableEditor?.setValue(JSON.stringify(variables, null, 2))
  }
  return (
    <div className="operations">
      <h2>Examples</h2>
      <p>Each opens in a new tab with its variables. Run it with the play button or with Ctrl+Enter (Cmd+Enter on a Mac) in the editor.</p>
      {OPERATIONS.map(({ group, operations }) => (
        <section key={group}>
          <h3>{group}</h3>
          <ul>{operations.map((o) => <li key={o.name}><button type="button" onClick={() => open(o)}>{o.name}</button></li>)}</ul>
        </section>
      ))}
    </div>
  )
}

const plugins = [examples, ...DEFAULT_PLUGINS]

export default function Playground() {
  return (
    <div className="playground">
      <header className="top">
        <h1>Observatório</h1>
        <span>GraphQL playground, read-only</span>
        <span className="spacer" />
        <a href="/">Research workspace</a>
      </header>
      <GraphiQL
        transport={transport} plugins={plugins} visiblePlugin={examples} brand="Observatório" isHeadersEditorEnabled={false}
        defaultEditorToolsVisibility="variables" initialQuery={OPERATIONS[0]!.operations[0]!.query}
        initialVariables={JSON.stringify(OPERATIONS[0]!.operations[0]!.variables, null, 2)}
      />
    </div>
  )
}
