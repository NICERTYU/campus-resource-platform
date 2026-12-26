import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import router from '../router'
import { useAuth } from '../stores/auth'

// Test real route guards without loading page widgets; UI and browser tests cover the real pages.
vi.mock('../pages/Seats.vue', () => ({ default: { render: () => null } }))
vi.mock('../pages/Repairs.vue', () => ({ default: { render: () => null } }))
vi.mock('../pages/Applications.vue', () => ({ default: { render: () => null } }))
vi.mock('../pages/Accounts.vue', () => ({ default: { render: () => null } }))
vi.mock('../pages/Statistics.vue', () => ({ default: { render: () => null } }))
vi.mock('../pages/Login.vue', () => ({ default: { render: () => null } }))
vi.mock('../pages/Register.vue', () => ({ default: { render: () => null } }))

beforeEach(() => {
  setActivePinia(createPinia())
  useAuth().initialized = true
})
describe('registration and account route access', () => {
  it('lets unauthenticated students open registration and protects account administration', async () => {
    await router.push('/register')
    expect(router.currentRoute.value.path).toBe('/register')
    await router.push('/admin/accounts')
    expect(router.currentRoute.value.path).toBe('/login')
    await router.push('/admin/statistics')
    expect(router.currentRoute.value.path).toBe('/login')
  })
  it('denies account management to student roles and redirects authenticated registration to seats', async () => {
    useAuth().user = {
      id: 2,
      username: 'student',
      displayName: '学生',
      department: 'CS',
      roles: ['STUDENT'],
    }
    await router.push('/admin/accounts')
    expect(router.currentRoute.value.path).toBe('/seats')
    await router.push('/admin/statistics')
    expect(router.currentRoute.value.path).toBe('/seats')
    await router.push('/register')
    expect(router.currentRoute.value.path).toBe('/seats')
  })
  it('routes technicians and applicants away from student pages', async () => {
    const auth = useAuth()
    auth.user = {
      id: 3,
      username: 'tech',
      displayName: '维修员',
      department: '',
      roles: ['TECHNICIAN'],
    }
    for (const path of ['/login', '/bookings', '/seats', '/admin', '/applications']) {
      await router.push(path)
      expect(router.currentRoute.value.path).toBe('/repairs')
    }
    auth.user.roles = ['APPLICANT']
    await router.push('/seats')
    await router.push('/repairs')
    expect(router.currentRoute.value.path).toBe('/applications')
    auth.user.roles = ['TECHNICIAN', 'STUDENT']
    await router.push('/seats')
    expect(router.currentRoute.value.path).toBe('/seats')
  })
  it('allows administrators to open the dedicated account page', async () => {
    useAuth().user = {
      id: 1,
      username: 'admin',
      displayName: '管理员',
      department: '',
      roles: ['ADMIN'],
    }
    await router.push('/admin/accounts')
    expect(router.currentRoute.value.path).toBe('/admin/accounts')
    expect(router.currentRoute.value.meta.admin).toBe(true)
    await router.push('/admin/statistics')
    expect(router.currentRoute.value.path).toBe('/admin/statistics')
    expect(router.currentRoute.value.meta.admin).toBe(true)
  })
})
