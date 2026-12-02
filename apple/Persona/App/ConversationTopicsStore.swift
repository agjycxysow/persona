import Foundation
import Observation
import PersonaWire

/// Per-conversation observable cell so observing one chat's Conversation Topics never redraws other chats (P5).
@MainActor @Observable
final class ConversationTopicsCell {
    enum State: Equatable {
        case idle
        case loading
        case hidden
        case empty(ConversationTopicBoard, ConversationTopicLabels)
        case ready(ConversationTopicBoard, ConversationTopicLabels, refreshing: Bool, mutating: Bool, actionError: String?)
        case unavailable(String?)
        case unknown(String?)
    }

    private(set) var state: State = .idle
    private(set) var badge = ConversationTopicsBadge()
    private(set) var grouped = GroupedConversationTopics()

    /// Applies an authoritative server read; updates derived badge and groups once per state change (P4).
    func apply(read: ConversationTopicsRead, preservingActionError: Bool = false) {
        let actionError: String?
        if preservingActionError, case .ready(_, _, _, _, let currentActionError) = state {
            actionError = currentActionError
        } else {
            actionError = nil
        }
        if read.capability != .available || read.board == nil {
            let label = read.labels.unavailable.trimmingCharacters(in: .whitespacesAndNewlines)
            setState(.unavailable(label.isEmpty ? nil : label))
            return
        }
        guard let board = read.board else {
            setState(.unavailable(nil))
            return
        }
        if board.hasSubstantivePresence {
            setState(.ready(board, read.labels, refreshing: false, mutating: false, actionError: actionError))
        } else {
            setState(.empty(board, read.labels))
        }
    }

    func setState(_ next: State) {
        if state != next {
            state = next
        }
        let nextBadge: ConversationTopicsBadge
        let nextGrouped: GroupedConversationTopics
        if case .ready(let board, _, _, _, _) = next {
            let total = max(board.counts.total, board.topics.count)
            let needs = board.counts.needsAction
            nextBadge = ConversationTopicsBadge(shown: needs > 0 || total > 0, needsAction: needs, total: total)
            nextGrouped = board.groupedTopics()
        } else {
            nextBadge = ConversationTopicsBadge()
            nextGrouped = GroupedConversationTopics()
        }
        if badge != nextBadge { badge = nextBadge }
        if grouped != nextGrouped { grouped = nextGrouped }
    }

    var currentVersion: Int64? {
        switch state {
        case .ready(let board, _, _, _, _): board.version
        case .empty(let board, _): board.version
        default: nil
        }
    }
}

/// Bounded in-memory cache of Conversation Topics boards keyed by `(group, conversation)` (P11).
@MainActor
final class ConversationTopicsStore {
    static let shared = ConversationTopicsStore()

    nonisolated struct Scope: Hashable, Sendable {
        var group: String
        var conversation: String
    }

    private static let maxEntries = 32
    private var cells: [Scope: ConversationTopicsCell] = [:]
    private var order: [Scope] = []
    private var inflight: [Scope: Task<Void, Never>] = [:]

    func cell(for key: SessionKey) -> ConversationTopicsCell {
        let scope = Scope(group: key.group, conversation: key.sessionID)
        touch(scope)
        if let existing = cells[scope] { return existing }
        let created = ConversationTopicsCell()
        cells[scope] = created
        evictIfNeeded()
        return created
    }

    func load(key: SessionKey, features: Set<String>, api: APIClient?, silent: Bool = false) async {
        let scope = Scope(group: key.group, conversation: key.sessionID)
        let cell = cell(for: key)
        guard features.contains(ConversationTopicsWire.feature) else {
            cell.setState(.unavailable(nil))
            return
        }
        guard let api else {
            cell.setState(.unavailable(nil))
            return
        }
        if !silent {
            if case .ready = cell.state {
                // Keep showing the last good board while refreshing in place.
            } else {
                cell.setState(.loading)
            }
        }
        do {
            let read = try await api.conversationTopics(conversation: key.sessionID)
            guard !Task.isCancelled else { return }
            cell.apply(read: read, preservingActionError: silent)
        } catch is CancellationError {
            return
        } catch {
            guard !Task.isCancelled else { return }
            if let apiError = error as? APIError,
               apiError.status == 404,
               apiError.code == "conversation_topics_not_found" {
                cell.setState(.hidden)
                return
            }
            let message = error.shown ?? error.localizedDescription
            if case .ready(let board, let labels, _, _, _) = cell.state, silent {
                cell.setState(.ready(board, labels, refreshing: false, mutating: false, actionError: message))
            } else {
                cell.setState(.unknown(message))
            }
        }
        _ = scope
    }

    func invalidate(conversation: String, version: Int64, group: String, features: Set<String>, api: APIClient?) {
        let scope = Scope(group: group, conversation: conversation)
        guard let cell = cells[scope] else { return }
        if let current = cell.currentVersion, version > 0, current >= version {
            // Re-read even on same version only if refreshing was active; otherwise skip duplicate work.
            if case .ready(_, _, let refreshing, _, _) = cell.state, !refreshing {
                return
            }
        }
        let key = SessionKey(group: group, machineID: "", sessionID: conversation)
        inflight[scope]?.cancel()
        inflight[scope] = Task { [weak self] in
            await self?.load(key: key, features: features, api: api, silent: true)
        }
    }

    func reconnect(group: String, features: Set<String>, api: APIClient?) {
        for (scope, cell) in cells where scope.group == group {
            if !features.contains(ConversationTopicsWire.feature) {
                cell.setState(.unavailable(nil))
                continue
            }
            let key = SessionKey(group: group, machineID: "", sessionID: scope.conversation)
            inflight[scope]?.cancel()
            inflight[scope] = Task { [weak self] in
                await self?.load(key: key, features: features, api: api, silent: true)
            }
        }
    }

    func refresh(key: SessionKey, features: Set<String>, api: APIClient?) async {
        let cell = cell(for: key)
        guard let api else { return }
        if case .ready(let board, let labels, _, let mutating, _) = cell.state {
            cell.setState(.ready(board, labels, refreshing: true, mutating: mutating, actionError: nil))
        }
        do {
            try await api.refreshConversationTopics(conversation: key.sessionID)
            await load(key: key, features: features, api: api, silent: true)
        } catch is CancellationError {
            return
        } catch {
            reportActionError(error, on: cell, key: key, features: features, api: api)
        }
    }

    func addTopic(
        key: SessionKey,
        title: String,
        resolved: Bool,
        resolution: String,
        features: Set<String>,
        api: APIClient?
    ) async {
        let trimmedTitle = title.trimmingCharacters(in: .whitespacesAndNewlines)
        let trimmedResolution = resolution.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedTitle.isEmpty, (!resolved || !trimmedResolution.isEmpty), let api else { return }
        let cell = cell(for: key)
        guard let version = cell.currentVersion else { return }
        setMutating(true, on: cell)
        do {
            let read = try await api.addConversationTopic(
                conversation: key.sessionID,
                input: ConversationTopicAddInput(
                    expectedVersion: version,
                    title: trimmedTitle,
                    status: resolved ? .resolved : .needsAction,
                    resolution: trimmedResolution.isEmpty ? nil : trimmedResolution
                )
            )
            cell.apply(read: read)
        } catch is CancellationError {
            return
        } catch {
            reportActionError(error, on: cell, key: key, features: features, api: api)
        }
    }

    func resolveTopic(
        key: SessionKey,
        topic: ConversationTopic,
        resolution: String,
        features: Set<String>,
        api: APIClient?
    ) async {
        let trimmed = resolution.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        await patchTopic(
            key: key,
            itemID: topic.id,
            input: ConversationTopicPatchInput(
                expectedVersion: cell(for: key).currentVersion ?? 0,
                status: .resolved,
                resolution: trimmed
            ),
            features: features,
            api: api
        )
    }

    func reopenTopic(key: SessionKey, topic: ConversationTopic, features: Set<String>, api: APIClient?) async {
        await patchTopic(
            key: key,
            itemID: topic.id,
            input: ConversationTopicPatchInput(
                expectedVersion: cell(for: key).currentVersion ?? 0,
                status: .needsAction
            ),
            features: features,
            api: api
        )
    }

    func deleteTopic(key: SessionKey, topic: ConversationTopic, features: Set<String>, api: APIClient?) async {
        await patchTopic(
            key: key,
            itemID: topic.id,
            input: ConversationTopicPatchInput(
                expectedVersion: cell(for: key).currentVersion ?? 0,
                deleted: true
            ),
            features: features,
            api: api
        )
    }

    func dismissError(key: SessionKey) {
        let cell = cell(for: key)
        if case .ready(let board, let labels, let refreshing, let mutating, _) = cell.state {
            cell.setState(.ready(board, labels, refreshing: refreshing, mutating: mutating, actionError: nil))
        }
    }

    func forget() {
        for task in inflight.values { task.cancel() }
        inflight.removeAll()
        cells.removeAll()
        order.removeAll()
    }

    private func patchTopic(
        key: SessionKey,
        itemID: String,
        input: ConversationTopicPatchInput,
        features: Set<String>,
        api: APIClient?
    ) async {
        guard let api else { return }
        let cell = cell(for: key)
        setMutating(true, on: cell)
        do {
            let read = try await api.patchConversationTopic(conversation: key.sessionID, itemID: itemID, input: input)
            cell.apply(read: read)
        } catch is CancellationError {
            return
        } catch {
            reportActionError(error, on: cell, key: key, features: features, api: api)
        }
    }

    private func setMutating(_ value: Bool, on cell: ConversationTopicsCell) {
        if case .ready(let board, let labels, let refreshing, _, _) = cell.state {
            cell.setState(.ready(board, labels, refreshing: refreshing, mutating: value, actionError: nil))
        }
    }

    private func reportActionError(
        _ error: Error,
        on cell: ConversationTopicsCell,
        key: SessionKey,
        features: Set<String>,
        api: APIClient?
    ) {
        let apiError = error as? APIError
        if apiError?.status == 404, apiError?.code == "conversation_topics_not_found" {
            cell.setState(.hidden)
            return
        }
        let isConflict = apiError?.code == "conversation_topics_conflict"
        let message: String
        if isConflict, let serverMessage = apiError?.message, !serverMessage.isEmpty {
            message = serverMessage
        } else if isConflict {
            message = String(localized: "This review changed elsewhere. Showing the latest version. [Conversation Topics]")
        } else {
            message = error.shown ?? error.localizedDescription
        }
        if case .ready(let board, let labels, _, _, _) = cell.state {
            cell.setState(.ready(board, labels, refreshing: false, mutating: false, actionError: message))
        }
        if isConflict {
            let scope = Scope(group: key.group, conversation: key.sessionID)
            inflight[scope]?.cancel()
            inflight[scope] = Task { [weak self] in
                await self?.load(key: key, features: features, api: api, silent: true)
            }
        }
    }

    private func touch(_ scope: Scope) {
        if let index = order.firstIndex(of: scope) {
            order.remove(at: index)
        }
        order.append(scope)
    }

    private func evictIfNeeded() {
        while order.count > Self.maxEntries {
            let oldest = order.removeFirst()
            inflight.removeValue(forKey: oldest)?.cancel()
            cells.removeValue(forKey: oldest)
        }
    }
}
