import { Want } from '@kit.AbilityKit';
import { preferences } from '@kit.ArkData';
import { FormExtensionAbility, formBindingData, formInfo, formProvider } from '@kit.FormKit';
import { defaultWidgetSnapshot, parseWidgetSnapshot, toFormBindingObject, WidgetSnapshot } from '../core/WidgetSnapshot';

export const WIDGET_PREFS_NAME: string = 'persona_widget_store';
export const WIDGET_SNAPSHOT_KEY: string = 'snapshot';
export const WIDGET_FORM_IDS_KEY: string = 'form_ids';
export const WIDGET_FORM_DIMS_KEY: string = 'form_dims';

function dimensionLabel(rawDimension: Object | undefined): string {
  const num = typeof rawDimension === 'number' ? rawDimension : Number(rawDimension);
  if (num === formInfo.FormDimension.Dimension_2_2) return '2*2';
  if (num === formInfo.FormDimension.Dimension_4_4) return '4*4';
  return '2*4';
}

function parseFormIds(raw: string): string[] {
  if (!raw) return [];
  try {
    const parsed = JSON.parse(raw) as Object;
    if (!Array.isArray(parsed)) return [];
    const items = parsed as Object[];
    const ids: string[] = [];
    for (const item of items) {
      if (typeof item === 'string' && item.trim().length > 0 && !ids.includes(item.trim())) {
        ids.push(item.trim());
      }
    }
    return ids;
  } catch (_) {
    return [];
  }
}

function parseFormDims(raw: string): Record<string, string> {
  const dims: Record<string, string> = {};
  if (!raw) return dims;
  try {
    const parsed = JSON.parse(raw) as Object;
    if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) return dims;
    const rec = parsed as Record<string, Object>;
    for (const key of Object.keys(rec)) {
      const value = rec[key];
      if (value === '2*2' || value === '2*4' || value === '4*4') {
        dims[key] = value as string;
      }
    }
  } catch (_) {}
  return dims;
}

export default class PersonaFormAbility extends FormExtensionAbility {
  private readStoredSnapshot(): WidgetSnapshot {
    try {
      const store = preferences.getPreferencesSync(this.context, { name: WIDGET_PREFS_NAME });
      const raw = store.getSync(WIDGET_SNAPSHOT_KEY, '') as string;
      return parseWidgetSnapshot(raw);
    } catch (_) {
      return defaultWidgetSnapshot();
    }
  }

  private readFormDimension(formId: string): string {
    if (!formId) return '2*4';
    try {
      const store = preferences.getPreferencesSync(this.context, { name: WIDGET_PREFS_NAME });
      const dims = parseFormDims(store.getSync(WIDGET_FORM_DIMS_KEY, '') as string);
      return dims[formId] || '2*4';
    } catch (_) {
      return '2*4';
    }
  }

  private recordForm(formId: string, dimension?: string): void {
    if (!formId) return;
    try {
      const store = preferences.getPreferencesSync(this.context, { name: WIDGET_PREFS_NAME });
      const ids = parseFormIds(store.getSync(WIDGET_FORM_IDS_KEY, '') as string);
      if (!ids.includes(formId)) {
        ids.push(formId);
        store.putSync(WIDGET_FORM_IDS_KEY, JSON.stringify(ids));
      }
      if (dimension) {
        const dims = parseFormDims(store.getSync(WIDGET_FORM_DIMS_KEY, '') as string);
        dims[formId] = dimension;
        store.putSync(WIDGET_FORM_DIMS_KEY, JSON.stringify(dims));
      }
      store.flush().catch(() => {});
    } catch (_) {}
  }

  private forgetForm(formId: string): void {
    if (!formId) return;
    try {
      const store = preferences.getPreferencesSync(this.context, { name: WIDGET_PREFS_NAME });
      const ids = parseFormIds(store.getSync(WIDGET_FORM_IDS_KEY, '') as string).filter((id: string) => id !== formId);
      store.putSync(WIDGET_FORM_IDS_KEY, JSON.stringify(ids));
      const dims = parseFormDims(store.getSync(WIDGET_FORM_DIMS_KEY, '') as string);
      if (dims[formId] !== undefined) {
        const nextDims: Record<string, string> = {};
        for (const key of Object.keys(dims)) {
          if (key !== formId) nextDims[key] = dims[key];
        }
        store.putSync(WIDGET_FORM_DIMS_KEY, JSON.stringify(nextDims));
      }
      store.flush().catch(() => {});
    } catch (_) {}
  }

  private pushFormUpdate(formId: string, dimension?: string): void {
    if (!formId) return;
    try {
      const snapshot = this.readStoredSnapshot();
      const dim = dimension || this.readFormDimension(formId);
      const binding = formBindingData.createFormBindingData(toFormBindingObject(snapshot, dim));
      formProvider.updateForm(formId, binding).catch(() => {});
    } catch (_) {}
  }

  onAddForm(want: Want): formBindingData.FormBindingData {
    const params = want.parameters || {};
    const rawId = params[formInfo.FormParam.IDENTITY_KEY];
    const formId = typeof rawId === 'string' ? rawId : rawId !== undefined ? String(rawId) : '';
    const dim = dimensionLabel(params[formInfo.FormParam.DIMENSION_KEY]);
    this.recordForm(formId, dim);
    const snapshot = this.readStoredSnapshot();
    return formBindingData.createFormBindingData(toFormBindingObject(snapshot, dim));
  }

  onCastToNormalForm(formId: string): void {
    this.recordForm(formId);
  }

  onUpdateForm(formId: string, _wantParams?: Record<string, Object>): void {
    this.pushFormUpdate(formId);
  }

  onFormEvent(formId: string, _message: string): void {
    this.pushFormUpdate(formId);
  }

  onSizeChanged(formId: string, newDimension: formInfo.FormDimension, _newRect: formInfo.Rect): void {
    const dim = dimensionLabel(newDimension);
    this.recordForm(formId, dim);
    this.pushFormUpdate(formId, dim);
  }

  onRemoveForm(formId: string): void {
    this.forgetForm(formId);
  }
}
