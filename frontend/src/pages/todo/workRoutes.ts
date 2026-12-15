export function workProjectsHref(projectId?: string) {
  return projectId ? `#/todos/projects?${new URLSearchParams({ project: projectId })}` : '#/todos/projects'
}

export function workTasksHref(projectId?: string, todoId?: string) {
  const params = new URLSearchParams()
  if (projectId) params.set('project', projectId)
  if (todoId) params.set('todo', todoId)
  return params.size ? `#/todos/tasks?${params}` : '#/todos/tasks'
}
