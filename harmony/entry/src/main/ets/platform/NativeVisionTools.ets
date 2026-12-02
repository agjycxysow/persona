import { fileIo } from '@kit.CoreFileKit';
import { image } from '@kit.ImageKit';
import { photoAccessHelper } from '@kit.MediaLibraryKit';
import { textRecognition } from '@kit.CoreVisionKit';

export interface OcrPickResult {
  cancelled: boolean;
  supported: boolean;
  text: string;
}

export class NativeVisionTools {
  static isImageAnalyzerSupported(): boolean {
    try {
      return canIUse('SystemCapability.AI.VisionImageAnalyzer');
    } catch (_) {
      return false;
    }
  }

  static isOcrSupported(): boolean {
    try {
      return canIUse('SystemCapability.AI.OCR.TextRecognition');
    } catch (_) {
      return false;
    }
  }

  static isDocScanSupported(): boolean {
    try {
      return canIUse('SystemCapability.AI.Component.DocScan');
    } catch (_) {
      return false;
    }
  }

  static async recognizeTextFromPixelMap(pixelMap: image.PixelMap | undefined): Promise<string> {
    if (!pixelMap || !NativeVisionTools.isOcrSupported()) return '';
    let initialized = false;
    try {
      initialized = await textRecognition.init();
      if (!initialized) return '';
      const result = await textRecognition.recognizeText({ pixelMap: pixelMap }, { isDirectionDetectionSupported: true });
      return (result?.value || '').trim();
    } catch (_) {
      return '';
    } finally {
      if (initialized) {
        try { await textRecognition.release(); } catch (_) {}
      }
    }
  }

  static async recognizeTextFromUri(uri: string): Promise<string> {
    if (!uri || !NativeVisionTools.isOcrSupported()) return '';
    let file: fileIo.File | undefined = undefined;
    let source: image.ImageSource | undefined = undefined;
    let pixelMap: image.PixelMap | undefined = undefined;
    try {
      file = fileIo.openSync(uri, fileIo.OpenMode.READ_ONLY);
      source = image.createImageSource(file.fd);
      const info = await source.getImageInfo();
      const maxDim = Math.max(info.size.width, info.size.height);
      const scale = maxDim > 2048 ? 2048 / maxDim : 1;
      pixelMap = await source.createPixelMap({
        desiredPixelFormat: image.PixelMapFormat.RGBA_8888,
        desiredSize: {
          width: Math.max(1, Math.round(info.size.width * scale)),
          height: Math.max(1, Math.round(info.size.height * scale))
        }
      });
      return await NativeVisionTools.recognizeTextFromPixelMap(pixelMap);
    } catch (_) {
      return '';
    } finally {
      try { await pixelMap?.release(); } catch (_) {}
      try { await source?.release(); } catch (_) {}
      if (file) {
        try { fileIo.closeSync(file); } catch (_) {}
      }
    }
  }

  static async pickImageAndRecognizeText(): Promise<OcrPickResult> {
    if (!NativeVisionTools.isOcrSupported()) {
      return { cancelled: false, supported: false, text: '' };
    }
    try {
      const picker = new photoAccessHelper.PhotoViewPicker();
      const res = await picker.select({
        MIMEType: photoAccessHelper.PhotoViewMIMETypes.IMAGE_TYPE,
        maxSelectNumber: 1
      });
      const uris = res?.photoUris || [];
      if (uris.length === 0) {
        return { cancelled: true, supported: true, text: '' };
      }
      const text = await NativeVisionTools.recognizeTextFromUri(uris[0]);
      return { cancelled: false, supported: true, text: text };
    } catch (_) {
      return { cancelled: false, supported: false, text: '' };
    }
  }
}
