export type Provider = 'telegram' | 'demo'

export interface Profile {
  id: string
  name: string
  provider: Provider
  createdAt: number
  lastUsedAt: number
  apiId?: number
  apiHash?: string
}

export interface StoragePart {
  messageId: number
  fileId?: string
  size: number
  offset: number
}

export interface StorageRef {
  provider: Provider
  messageId?: number
  fileId?: string
  localName?: string
  parts?: StoragePart[]
  partsComplete?: boolean
  toolMessageId?: number
  sha256?: string
}

export interface VfsNode {
  id: string
  parentId: string | null
  kind: 'folder' | 'file'
  name: string
  size: number
  mime: string
  createdAt: number
  updatedAt: number
  starred: boolean
  trashed: boolean
  /** Carpeta raíz administrada por el respaldo automático. */
  backup?: boolean
  /** Hash de la carpeta local para reconocer el respaldo aunque se pierda backup.json. */
  backupToken?: string
  /** Quién administra la carpeta de respaldo: el PC o el teléfono. */
  backupOwner?: 'pc' | 'android'
  /** Descripción del mensaje en Telegram (el "caption"), útil para buscar. */
  caption?: string
  storage?: StorageRef
}

/** Paletas de acento disponibles en Apariencia. */
export const ACCENT_PALETTES = [
  'blue',
  'cyan',
  'green',
  'lime',
  'amber',
  'orange',
  'red',
  'pink',
  'purple',
  'black'
] as const

export type AccentPalette = (typeof ACCENT_PALETTES)[number]

export interface VfsSettings {
  theme: 'light' | 'dark'
  view: 'grid' | 'list'
  /** Paleta de color de la app. Si falta se usa `blue`. */
  accent?: AccentPalette
  /** true cuando ya se hizo el escaneo inicial de este perfil. */
  firstScanDone?: boolean
}

/** Archivo del respaldo borrado a mano: no se vuelve a subir mientras no cambie. */
export interface BackupSkipEntry {
  size: number
  mtimeMs: number
  sha256: string
}

/** Configuración mínima del respaldo que viaja en el índice de Telegram. */
export interface VfsBackupMeta {
  enabled: boolean
  sourceDir: string
  folderName: string
  rootFolderId: string | null
  token?: string
  skipped?: Record<string, BackupSkipEntry>
}

/** Respaldo automático de una carpeta del teléfono (SAF), separado del respaldo del PC. */
export interface AndroidBackupMeta {
  enabled: boolean
  treeUri: string
  folderName: string
  rootFolderId: string | null
  token?: string
  skipped?: Record<string, BackupSkipEntry>
  updatedAt?: number
}

export interface VfsDb {
  version: number
  revision: number
  nodes: VfsNode[]
  settings: VfsSettings
  backup?: VfsBackupMeta
  androidBackup?: AndroidBackupMeta
  /** Lápidas de borrados definitivos: id del nodo -> instante (ms) del borrado. */
  tombstones?: Record<string, number>
  index?: {
    updatedAt: number
    messageId?: number
    /** Revisión local que ya está sincronizada con ese mensaje del índice. */
    revision?: number
  }
}

export interface DriveState {
  profile: Profile
  db: VfsDb
}

export type AuthStep =
  | 'idle'
  | 'connecting'
  | 'qr'
  | 'phone'
  | 'code'
  | 'password'
  | 'ready'
  | 'error'

export type AuthMethod = 'phone' | 'qr' | 'desktop'

export interface AuthState {
  step: AuthStep
  error?: string
  profile?: Profile
  qrDataUrl?: string
  method?: AuthMethod
}

export interface UploadProgress {
  id: string
  name: string
  progress: number
  status: 'queued' | 'uploading' | 'paused' | 'done' | 'error'
  kind?: 'upload' | 'download'
  error?: string
  size?: number
  speed?: number
  eta?: number
  /** Archivo actual del lote de respaldo. */
  detail?: string
  /** Índice dentro del lote (1-based) y total de archivos. */
  index?: number
  total?: number
  /** Lote de subida: permite cancelar toda la cola de una vez. */
  batchId?: string
}

export interface ScanProgress {
  phase: 'scanning' | 'done'
  scanned: number
  added: number
  filter?: string
  error?: string
}

export type DuplicateAction = 'copy' | 'replace'

export interface DuplicateMatch {
  id: string
  name: string
  path: string
  createdAt: number
}

export interface UploadAnalysisFile {
  path: string
  name: string
  size: number
  split: boolean
  parts: number
  sha256?: string
  duplicates: DuplicateMatch[]
}

export interface UploadAnalysis {
  premium: boolean
  maxBytes: number
  partSize: number
  files: UploadAnalysisFile[]
  needsSplit: boolean
}

export interface PendingUpload {
  nodeId: string
  name: string
  size: number
  uploadedBytes: number
  uploadedParts: number
  totalParts: number
  source: string
  resumable: boolean
}

export interface Bootstrap {
  profiles: Profile[]
  active: DriveState | null
}

export interface TelegramCredentials {
  apiId: string
  apiHash: string
}

/**
 * Credenciales de la API tal como se muestran en Ajustes.
 *
 * Nunca lleva los valores completos: el `api_hash` solo se guarda cifrado y el
 * renderer no lo necesita para nada. Solo se envían formas parciales para que
 * el usuario reconozca cuáles tiene puestas.
 */
export interface CredentialsInfo {
  /** `api_id` enmascarado, p. ej. `1234••••`. */
  apiIdMasked: string
  /** `api_hash` enmascarado, p. ej. `1a2b••••••••3f4e`. */
  apiHashMasked: string
  /** De dónde salen: archivo cifrado, un perfil antiguo o variables de entorno. */
  source: 'saved' | 'profile' | 'env'
}

export interface BackupConfigInput {
  enabled: boolean
  sourceDir: string
  folderName: string
}

export interface BackupInfo {
  enabled: boolean
  sourceDir: string
  folderName: string
  rootFolderId: string | null
  running: boolean
  paused: boolean
  /** true solo mientras hay una subida real en curso (no en escaneos vacíos). */
  uploading: boolean
  /** false si la carpeta local configurada no existe o no es accesible. */
  sourceValid: boolean
  files: number
  /** Archivos que borraste del respaldo y no se volverán a subir. */
  skipped: number
  /** Progreso del lote actual. */
  currentFile?: string
  currentIndex?: number
  currentTotal?: number
  currentProgress?: number
  currentSpeed?: number
  currentEta?: number
  lastScanAt?: number
  lastError?: string
}

export interface RestoreRequest {
  /** Nodo raíz (carpeta o archivo) a restaurar. */
  ids: string[]
  /** Carpeta local de destino. Si falta, la app pide elegirla. */
  destination?: string
  /** `restore` = desde el respaldo; `download` = descarga normal de carpetas. */
  mode?: 'restore' | 'download'
}

export interface RestoreResult {
  destination: string
  restored: number
  failed: number
}

export interface UpdateInfo {
  current: string
  latest: string | null
  hasUpdate: boolean
  releaseUrl?: string
  downloadUrl?: string
  publishedAt?: string
  notes?: string
  /** Motivo si no se pudo comprobar (sin red, límite de GitHub, etc.). */
  error?: string
}

/** Resultado de la vista previa de un .docx (HTML ya convertido por Mammoth). */
export interface DocxPreviewResult {
  html: string
  messages: string[]
}

/** Resultado de la vista previa de texto plano (.txt, código, CSV...). */
export interface TextPreviewResult {
  text: string
  /** true si se recortó por tamaño (se muestran los primeros caracteres). */
  truncated: boolean
  /** Tamaño total del archivo en bytes. */
  size: number
  /** Bytes leídos para la vista previa. */
  bytesRead: number
}

export interface PdfUnlockResult {
  ok: boolean
  /** PDF descifrado (copia de trabajo). Solo presente si ok = true. */
  data?: Uint8Array
  code?: 'password' | 'error'
  error?: string
}

export interface SavePdfRequest {
  nodeId: string
  parentId: string | null
  name: string
  data: Uint8Array
  /** true = reemplazar el original (el nodo actual pasa a la papelera). */
  replace: boolean
}

export interface SavePdfResult {
  nodeId: string
  name: string
}

export interface PickedPdfFile {
  name: string
  data: Uint8Array
}
