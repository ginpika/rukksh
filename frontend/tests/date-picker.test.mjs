import assert from 'node:assert/strict'
import { describe, it } from 'node:test'
import {
  buildCalendarCells,
  datePopoverPosition,
  daysInMonth,
  isDateOutOfBounds,
  isMonthOutOfBounds,
  parseIsoDate,
  parseIsoDateTime,
  parseIsoMonth,
  shiftMonth,
} from '../src/components/datePickerModel.ts'

describe('datePickerModel', () => {
  it('validates calendar dates including leap years and rejects invalid dates', () => {
    assert.deepEqual(parseIsoDate('2024-02-29'), { year: 2024, month: 2, day: 29 })
    assert.equal(parseIsoDate('2025-02-29'), null)
    assert.equal(parseIsoDate('2026-13-01'), null)
    assert.equal(parseIsoDate('2026-04-31'), null)
    assert.equal(daysInMonth(2024, 2), 29)
    assert.equal(daysInMonth(2026, 2), 28)
  })

  it('parses ISO months and datetimes with either T or space separator', () => {
    assert.deepEqual(parseIsoMonth('2026-12'), { year: 2026, month: 12 })
    assert.equal(parseIsoMonth('2026-00'), null)
    assert.deepEqual(parseIsoDateTime('2026-12-15T09:45'), { year: 2026, month: 12, day: 15, hour: 9, minute: 45 })
    assert.deepEqual(parseIsoDateTime('2026-12-15 23:59'), { year: 2026, month: 12, day: 15, hour: 23, minute: 59 })
    assert.equal(parseIsoDateTime('2026-12-15T24:00'), null)
  })

  it('builds a Monday-first 42-day grid with accurate outside, today, and min/max disabled flags', () => {
    const cells = buildCalendarCells(2026, 12, '2026-12-15', '2026-12-05', '2026-12-20')
    assert.equal(cells.length, 42)
    // 2026-12-01 is Tuesday -> index 0 is Monday 2026-11-30 (outside & disabled)
    assert.equal(cells[0].iso, '2026-11-30')
    assert.equal(cells[0].outside, true)
    assert.equal(cells[0].disabled, true)
    assert.equal(cells[1].iso, '2026-12-01')
    assert.equal(cells[1].outside, false)
    assert.equal(cells[1].disabled, true)
    const dec15 = cells.find(c => c.iso === '2026-12-15')
    assert.ok(dec15)
    assert.equal(dec15.today, true)
    assert.equal(dec15.disabled, false)
    const dec21 = cells.find(c => c.iso === '2026-12-21')
    assert.equal(dec21?.disabled, true)
  })

  it('shifts months cleanly across year boundaries and checks bounds', () => {
    assert.deepEqual(shiftMonth(2026, 1, -1), { year: 2025, month: 12 })
    assert.deepEqual(shiftMonth(2026, 12, 1), { year: 2027, month: 1 })
    assert.equal(isDateOutOfBounds('2026-10-01', '2026-10-01', '2026-10-15'), false)
    assert.equal(isDateOutOfBounds('2026-09-30', '2026-10-01', '2026-10-15'), true)
    assert.equal(isMonthOutOfBounds('2026-12', '2026-01', '2026-12'), false)
    assert.equal(isMonthOutOfBounds('2027-01', '2026-01', '2026-12'), true)
  })

  it('flips popover above trigger near bottom edge and clamps horizontally', () => {
    const pos = datePopoverPosition(
      { left: 320, right: 380, width: 60, top: 760, bottom: 796 },
      { width: 390, height: 844 },
      276,
      316,
      'start',
    )
    assert.equal(pos.above, true)
    assert.ok(pos.left >= 8 && pos.left + pos.width <= 382)
  })
})
