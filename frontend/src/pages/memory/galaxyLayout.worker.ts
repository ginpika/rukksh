import { forceLayout } from '../../components/graphLayout'

// Use the same physics as the knowledge graph, off the UI thread. Only IDs cross this boundary.
self.onmessage = ({ data }: MessageEvent<{ nodes: { id: string }[]; links: { from: string; to: string }[] }>) => {
  const { nodes, links } = data
  self.postMessage(forceLayout(nodes, links, { iters: Math.max(12, Math.min(145, Math.floor(55000 / nodes.length))) }))
}
