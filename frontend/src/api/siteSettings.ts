import { ApiError, requestJson } from './client'
import { apiFetch } from './desktop'

export type SiteSettingsView = {
  name: string
  customName: string | null
  defaultName: string
  customIcon: boolean
  iconVersion: string | null
  iconUrl: string
  icon512Url: string
  updatedAt: number | null
}

export type InstanceInfo = {
  mode: 'service' | 'desktop'
  os: string
  osVersion: string
  label: string
}

export const MAX_SITE_NAME_LENGTH = 64
export const MAX_SITE_ICON_BYTES = 4 * 1024 * 1024

export function isSiteSettingsView(value: unknown): value is SiteSettingsView {
  if (!value || typeof value !== 'object' || Array.isArray(value)) return false
  const v = value as Record<string, unknown>
  return typeof v.name === 'string'
    && typeof v.defaultName === 'string'
    && typeof v.customIcon === 'boolean'
    && typeof v.iconUrl === 'string'
}

export function isInstanceInfo(value: unknown): value is InstanceInfo {
  if (!value || typeof value !== 'object' || Array.isArray(value)) return false
  const v = value as Record<string, unknown>
  return (v.mode === 'service' || v.mode === 'desktop')
    && typeof v.os === 'string'
    && typeof v.osVersion === 'string'
    && typeof v.label === 'string'
}

export async function loadInstanceInfo(): Promise<InstanceInfo | null> {
  const res = await apiFetch('/api/settings/site/instance', { credentials: 'same-origin' })
  if (!res.ok) return null
  const data: unknown = await res.json().catch(() => null)
  return isInstanceInfo(data) ? data : null
}

export async function loadSiteSettings(): Promise<SiteSettingsView | null> {
  const res = await apiFetch('/api/site', { credentials: 'same-origin' })
  if (!res.ok) return null
  const data: unknown = await res.json().catch(() => null)
  return isSiteSettingsView(data) ? data : null
}

export function saveSiteName(name: string | null): Promise<SiteSettingsView> {
  return requestJson<SiteSettingsView>('/api/settings/site', {
    method: 'PUT',
    body: JSON.stringify({ name }),
  })
}

export async function uploadSiteIcon(file: File): Promise<SiteSettingsView> {
  const form = new FormData()
  form.append('file', file, file.name || 'site-icon.png')
  const res = await apiFetch('/api/settings/site/icon', {
    method: 'POST',
    credentials: 'same-origin',
    body: form,
  })
  if (!res.ok) {
    throw new ApiError(res.status, await res.text().catch(() => ''))
  }
  return res.json() as Promise<SiteSettingsView>
}

export function resetSiteIcon(): Promise<SiteSettingsView> {
  return requestJson<SiteSettingsView>('/api/settings/site/icon', {
    method: 'DELETE',
  })
}

/**
 * 将用户选择的任意图片（含 WebP / SVG / 矩形图）居中裁切为透明保真的 512×512 PNG。
 * 这样前端即可兼容 SVG / WebP，后端统一收 PNG 并再校验与派生多尺寸。
 */
export function prepareSiteIconFile(file: File): Promise<File> {
  if (file.size > MAX_SITE_ICON_BYTES * 2) {
    return Promise.reject(new Error('所选图片过大，请选择 8MB 以内的图片文件'))
  }
  return new Promise((resolve, reject) => {
    const objectUrl = URL.createObjectURL(file)
    const image = new Image()
    image.onload = () => {
      URL.revokeObjectURL(objectUrl)
      const side = 512
      const canvas = document.createElement('canvas')
      canvas.width = side
      canvas.height = side
      const ctx = canvas.getContext('2d')
      if (!ctx) {
        if (file.type === 'image/png' || file.type === 'image/jpeg' || file.type === 'image/gif') {
          resolve(file)
          return
        }
        reject(new Error('当前浏览器不支持图片处理，请上传 PNG 或 JPEG 图标'))
        return
      }
      ctx.clearRect(0, 0, side, side)
      const srcW = image.naturalWidth || image.width
      const srcH = image.naturalHeight || image.height
      if (!srcW || !srcH) {
        reject(new Error('图片尺寸无效，请更换文件重试'))
        return
      }
      const cropSide = Math.min(srcW, srcH)
      const sx = (srcW - cropSide) / 2
      const sy = (srcH - cropSide) / 2
      ctx.imageSmoothingEnabled = true
      ctx.imageSmoothingQuality = 'high'
      ctx.drawImage(image, sx, sy, cropSide, cropSide, 0, 0, side, side)
      canvas.toBlob(blob => {
        if (!blob) {
          reject(new Error('图标生成失败，请更换图片重试'))
          return
        }
        if (blob.size > MAX_SITE_ICON_BYTES) {
          reject(new Error('处理后的图标超过 4MB，请更换较小的图片'))
          return
        }
        resolve(new File([blob], 'site-icon.png', { type: 'image/png' }))
      }, 'image/png')
    }
    image.onerror = () => {
      URL.revokeObjectURL(objectUrl)
      reject(new Error('无法读取这张图片，请使用 PNG、JPEG、WebP 或 SVG 文件'))
    }
    image.src = objectUrl
  })
}
