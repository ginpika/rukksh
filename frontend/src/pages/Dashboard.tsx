import { AppIcon } from '../components/AppIcon'
import { useDashboardWindow } from './dashboard/dashboardContext'
import { DASHBOARD_TOOLS } from './dashboard/dashboardTabs'
import './dashboard.css'

export default function Dashboard() {
  const win = useDashboardWindow()
  return (
    <nav className="dash-launcher" data-page="dashboard" aria-label="工具入口">
      <h1 className="sr-only">Dashboard</h1>
      <ul className="dash-grid" role="list">
        {DASHBOARD_TOOLS.map(({ path, href, icon, label }) => (
          <li key={path}>
            <a className="dash-tool" href={win?.tabs.find(tab => tab.route === path)?.href ?? href}>
              <span className="dash-tool__icon"><AppIcon name={icon} size={24} /></span>
              <span>{label}</span>
            </a>
          </li>
        ))}
      </ul>
    </nav>
  )
}
