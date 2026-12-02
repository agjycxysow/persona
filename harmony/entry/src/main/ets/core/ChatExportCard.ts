/**
 * Pure TypeScript Share Card builder for Chat Export PNG Image Export (`#9468`)
 * aligned with `apple/Persona/Views/Chat/ChatExport.swift` & `ChatExportRenderer.swift`.
 * Zero ArkUI dependencies so host Node test suites can import directly.
 */

import type { ChatExportMessageInput, ChatExportOptions } from './ChatExport';
import {
  CHAT_EXPORT_DEFAULT_LIMIT,
  formatExportTimestamp,
  truncateExportText
} from './ChatExport';

export type ChatExportMode = 'markdown' | 'card';
export type ChatExportCardTheme = 'light' | 'dark';

export interface ChatExportCardMessage {
  readonly id: string;
  readonly role: 'user' | 'assistant';
  readonly speaker: string;
  readonly text: string;
  readonly timeLabel: string;
  readonly truncated: boolean;
}

export interface ChatExportCardModel {
  readonly title: string;
  readonly subtitle: string;
  readonly machineName: string;
  readonly modelName: string;
  readonly badgeText: string;
  readonly messages: ChatExportCardMessage[];
  readonly truncatedCount: number;
  readonly omittedMessagesCount: number;
  readonly footerText: string;
}

export interface ChatExportCardOptions extends ChatExportOptions {
  readonly maxMessages?: number;
  readonly footerText?: string;
}

export const CHAT_EXPORT_CARD_MAX_MESSAGES = 24;

export function buildChatExportCard(
  messages: readonly ChatExportMessageInput[],
  options: ChatExportCardOptions = {}
): ChatExportCardModel {
  const title = (options.title || '').trim() || 'Conversation';
  const machineName = (options.machineName || '').trim();
  const modelName = (options.modelName || '').trim();
  const userSpeaker = (options.userSpeaker || '').trim() || 'Me';
  const assistantSpeaker = (options.assistantSpeaker || '').trim() || 'Assistant';
  const includeTimestamps = options.includeTimestamps !== false;
  const limit = options.limit ?? CHAT_EXPORT_DEFAULT_LIMIT;
  const maxMessages = typeof options.maxMessages === 'number' && options.maxMessages > 0
    ? Math.floor(options.maxMessages)
    : CHAT_EXPORT_CARD_MAX_MESSAGES;
  const footerText = (options.footerText || '').trim() || 'Persona';

  const cardMessages: ChatExportCardMessage[] = [];
  let truncatedCount = 0;
  let firstAt = 0;
  let lastAt = 0;

  for (const msg of messages) {
    if (msg.role === 'work') continue;
    const clipped = truncateExportText(msg.text, limit, options.truncatedNotice);
    if (!clipped.text) continue;
    if (clipped.truncated) truncatedCount++;
    if (typeof msg.at === 'number' && Number.isFinite(msg.at) && msg.at > 0) {
      if (firstAt === 0 || msg.at < firstAt) firstAt = msg.at;
      if (msg.at > lastAt) lastAt = msg.at;
    }
    const role: 'user' | 'assistant' = msg.role === 'user' ? 'user' : 'assistant';
    const speaker = (msg.speaker || '').trim() || (role === 'user' ? userSpeaker : assistantSpeaker);
    cardMessages.push({
      id: msg.id || `msg-${cardMessages.length + 1}`,
      role: role,
      speaker: speaker,
      text: clipped.text,
      timeLabel: includeTimestamps ? formatExportTimestamp(msg.at) : '',
      truncated: clipped.truncated
    });
  }

  const keptMessages = cardMessages.slice(-maxMessages);
  const omittedMessagesCount = Math.max(0, cardMessages.length - keptMessages.length);
  const badgeParts: string[] = [];
  if (machineName) badgeParts.push(machineName);
  if (modelName) badgeParts.push(modelName);
  const badgeText = badgeParts.join(' · ');

  const subtitleParts: string[] = [];
  if (firstAt > 0) {
    const firstDay = formatExportTimestamp(firstAt).slice(0, 10);
    const lastDay = formatExportTimestamp(lastAt).slice(0, 10);
    subtitleParts.push(firstDay === lastDay ? firstDay : `${firstDay} – ${lastDay}`);
  }
  if (assistantSpeaker && assistantSpeaker !== title) subtitleParts.push(assistantSpeaker);

  return {
    title: title,
    subtitle: subtitleParts.join(' · '),
    machineName: machineName,
    modelName: modelName,
    badgeText: badgeText,
    messages: keptMessages,
    truncatedCount: truncatedCount,
    omittedMessagesCount: omittedMessagesCount,
    footerText: footerText
  };
}
