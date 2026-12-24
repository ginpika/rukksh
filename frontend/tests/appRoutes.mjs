import { readFileSync } from 'node:fs'
import ts from 'typescript'

function moduleUrl(relative, rewrite = source => source) {
  const source = readFileSync(new URL(relative, import.meta.url), 'utf8')
  const code = ts.transpileModule(source, {
    compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.ES2022 },
  }).outputText
  return `data:text/javascript;base64,${Buffer.from(rewrite(code)).toString('base64')}`
}

const routesUrl = moduleUrl('../src/shell/routes.ts')
export const { routeFromHash, agentConversationHref } = await import(routesUrl)
const codingNavUrl = moduleUrl('../src/pages/coding/navigation.ts')
export const tabs = await import(moduleUrl('../src/pages/dashboard/dashboardTabs.ts', source => source
  .replace("'../../shell/routes'", JSON.stringify(routesUrl))
  .replace("'../coding/navigation'", JSON.stringify(codingNavUrl))))
export function isKnownRoute(path) {
  const route = routeFromHash(path)
  return ['/', '/search', '/agent-conversation'].includes(route) || tabs.isDashboardRoute(route)
}
