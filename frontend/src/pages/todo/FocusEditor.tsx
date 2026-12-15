import { useState, type FormEvent } from 'react'
import type { FocusInput, PersonalFocus, TodoItem } from '../../api/todo'
import { DateTimePicker } from '../../components/DatePicker'
import FloatWindow from '../../components/FloatWindow'
import { Field, Select } from '../../components/formKit'
import { Button } from '../../components/ui'
import { useConfirmDialog } from '../../components/useConfirmDialog'
import { localInput, todoError } from './format'

export default function FocusEditor({ focus, todoId, items, busy, onClose, onSave, onDelete }: {
  focus?: PersonalFocus; todoId: string; items: TodoItem[]; busy: boolean
  onClose: () => void; onSave: (input: FocusInput, focus?: PersonalFocus) => Promise<void>
  onDelete: (focus: PersonalFocus) => Promise<void>
}) {
  const [selected, setSelected] = useState(focus?.todoId ?? todoId ?? items[0]?.id ?? '')
  const [start, setStart] = useState(() => localInput(focus?.startedAt ?? Date.now() - 30 * 60000))
  const [end, setEnd] = useState(() => localInput(focus?.endedAt ?? Date.now()))
  const [note, setNote] = useState(focus?.note ?? '')
  const [error, setError] = useState('')
  const { confirm: confirmDeleteFocus, dialog: deleteFocusDialog } = useConfirmDialog()
  const submit = async (event: FormEvent) => {
    event.preventDefault(); setError('')
    const startedAt = new Date(start).getTime(), endedAt = new Date(end).getTime()
    if (!selected || !Number.isFinite(startedAt) || !Number.isFinite(endedAt) || endedAt <= startedAt) { setError('请选择事项，且结束时间应晚于开始时间。'); return }
    try { await onSave({ todoId: selected, startedAt, endedAt, note, ...(focus ? { version: focus.version } : {}) }, focus) }
    catch (error) { setError(todoError(error)) }
  }
  const remove = async () => {
    if (!focus) return
    const ok = await confirmDeleteFocus({
      title: '删除这段投入记录？',
      description: '删除后会从投入统计中扣除，活动历程中保留修正记录。',
      confirmLabel: '确认删除',
      danger: true,
    })
    if (!ok) return
    setError(''); try { await onDelete(focus) } catch (error) { setError(todoError(error)) }
  }
  return <FloatWindow title={focus ? '修正投入记录' : '补记投入'} width={520} onClose={() => { if (!busy) onClose() }}>
    <form className="todo-form" onSubmit={submit}><fieldset disabled={busy}>
      <Field label="关联待办"><Select label="关联待办" value={selected} disabled={!!focus || busy} onChange={setSelected} searchable options={[{ value: '', label: '选择待办', disabled: true }, ...items.map(t => ({ value: t.id, label: t.title }))]} /></Field>
      <div className="todo-form-pair">
        <Field label="开始时间"><DateTimePicker value={start} disabled={busy} onChange={setStart} required /></Field>
        <Field label="结束时间"><DateTimePicker align="end" value={end} disabled={busy} onChange={setEnd} required /></Field>
      </div>
      <Field label="备注"><textarea value={note} onChange={e => setNote(e.target.value)} rows={3} maxLength={2000} /></Field>
      <p className="todo-secondary">按本地时区记录，允许跨天。请避开已记录的时段。</p>
      <div className="todo-actions"><Button type="submit" variant="primary">{busy ? '正在保存…' : '保存记录'}</Button>{focus && <Button type="button" variant="danger" onClick={() => void remove()}>删除记录</Button>}</div>
      {error && <p className="todo-error" role="alert">{error}</p>}
    </fieldset></form>
    {deleteFocusDialog}
  </FloatWindow>
}
