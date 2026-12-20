import { beforeEach, describe, expect, it, vi } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import ElementPlus from 'element-plus'
import Admin from '../pages/Admin.vue'
import { campusDate, isoHour } from '../lib/time'
import { useAuth } from '../stores/auth'
import { request } from '../lib/api'

vi.mock('../lib/api', async () => {
  const actual = await vi.importActual<typeof import('../lib/api')>('../lib/api')
  return { ...actual, request: vi.fn() }
})

beforeEach(() => {
  setActivePinia(createPinia())
  useAuth().user = {
    id: 1,
    username: 'admin',
    displayName: '系统管理员',
    department: 'CS',
    roles: ['ADMIN'],
  }
  vi.resetAllMocks()
})

describe('admin dual-application audit logs', () => {
  it('loads resource audit logs by default and switches to workflow audit logs cleanly', async () => {
    vi.mocked(request).mockImplementation(async (path) => {
      if (path === '/admin/classrooms') return []
      if (path === '/admin/settings') return { maxReservationHours: 4 }
      if (path === '/admin/check-in-codes') return []
      if (path.startsWith('/admin/audit-logs'))
        return [
          {
            id: 10,
            actorId: 1,
            actorName: '系统管理员',
            action: 'CLASSROOM_CREATED',
            objectType: 'classroom',
            objectId: 1,
            requestId: 'res-req-1',
            createdAt: '2026-10-12T10:00:00+08:00',
          },
        ]
      if (path.startsWith('/audit-logs'))
        return [
          {
            id: 21,
            actorId: 2,
            sourceType: 'M2',
            sourceId: 12,
            action: 'APPROVE',
            requestId: 'edge:wf-req-2',
            createdAt: '2026-10-12T10:05:00+08:00',
          },
        ]
      return []
    })

    const wrapper = mount(Admin, { global: { plugins: [ElementPlus] } })
    await flushPromises()

    await wrapper
      .findAll('[role="tab"]')
      .find((tab) => tab.text() === '操作日志')!
      .trigger('click')
    await flushPromises()

    expect(request).toHaveBeenCalledWith('/admin/audit-logs?page=1&pageSize=50')
    expect(wrapper.text()).toContain('新增教室')
    expect(wrapper.text()).toContain('classroom #1')
    expect(wrapper.text()).toContain('res-req-1')

    await wrapper
      .findAll('button')
      .find((button) => button.text() === '流程应用日志')!
      .trigger('click')
    await flushPromises()

    expect(request).toHaveBeenCalledWith('/audit-logs?page=1&pageSize=50')
    expect(wrapper.text()).toContain('审批通过')
    expect(wrapper.text()).toContain('M2 #12')
    expect(wrapper.text()).toContain('账号 #2')
    expect(wrapper.text()).toContain('edge:wf-req-2')
    wrapper.unmount()
  })
})

it('requests seat statistics through the following midnight and clears stale rows on room changes', async () => {
  vi.mocked(request).mockImplementation(async (path) => {
    if (path === '/admin/classrooms')
      return [{ id: 7, name: '知行101', openTime: '08:00', closeTime: '22:00' }]
    if (path === '/admin/settings') return { maxReservationHours: 4 }
    if (path.startsWith('/admin/seat-statistics'))
      return [{ classroomName: '统计结果', utilizationRate: 0.25 }]
    return []
  })
  const wrapper = mount(Admin, { global: { plugins: [ElementPlus] } })
  await flushPromises()
  await wrapper
    .findAll('[role="tab"]')
    .find((tab) => tab.text() === '运营统计')!
    .trigger('click')
  async function query() {
    await wrapper
      .findAll('button')
      .find((button) => button.text() === '查询统计')!
      .trigger('click')
    await flushPromises()
    return new URL(vi.mocked(request).mock.calls.at(-1)![0], 'http://localhost').searchParams
  }
  const all = await query()
  expect(all.get('to')).toBe(isoHour(campusDate(), 24))
  expect(all.has('classroomId')).toBe(false)
  expect(wrapper.text()).toContain('25.0%')
  wrapper
    .findAllComponents({ name: 'ElSelect' })
    .find((select) => select.props('placeholder') === '全部教室')!
    .vm.$emit('update:modelValue', 7)
  await flushPromises()
  expect(wrapper.text()).not.toContain('统计结果')
  expect((await query()).get('classroomId')).toBe('7')
  wrapper.unmount()
})
