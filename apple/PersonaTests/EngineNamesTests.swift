import Foundation
import PersonaWire
import Testing
@testable import Persona

/// Orca named as Orca on iOS (#17056, the web's #17053 and Android's #17054): host badges and the words that say where a
/// session's tab or workspace is never show the raw id or say herdr for another engine; a session live in two engines says
/// so; Orca's own chats offer the modes their row lists.
@MainActor struct EngineNamesTests {
    private static func session(_ fields: String) throws -> Session {
        let json = #"{"machine_id":"m","session_id":"s","title":"t","cwd":"/w","status":"idle","state":"idle"\#(fields)}"#
        return try JSON.decoder.decode(Session.self, from: Data(json.utf8))
    }

    @Test func engineNamesNeverShowARawId() {
        #expect(MachineEngine.displayName("orca") == "Orca")
        #expect(MachineEngine.displayName("herdr-core") == "Herdr App")
        #expect(MachineEngine.displayName("herdr") == "herdr")
        #expect(MachineEngine.displayName("future") == "future", "an engine this app does not know keeps its id")
    }

    /// Its pane's host, else its space's kind when that is an engine (an Orca chat has no pane), else herdr.
    @Test func aSessionsEngineByName() throws {
        #expect(try Self.session(#","pane_id":"orca:t1","space_kind":"orca""#).engineName == "Orca")
        #expect(try Self.session(#","space_kind":"orca","source_kind":"runtime","source_instance_id":"orca""#).engineName == "Orca")
        #expect(try Self.session(#","pane_id":"herdr-core:p","space_kind":"herdr-core""#).engineName == "Herdr App")
        #expect(try Self.session(#","pane_id":"w1:p1""#).engineName == "herdr")
        #expect(try Self.session(#","space_kind":"directory""#).engineName == "herdr")
        #expect(Session.engineName(host: Session.hostKind(pane: "orca:t2"), spaceKind: nil) == "Orca")
        #expect(Session.hostKind(pane: "") == nil)
    }

    /// The other hosts a session is live in decode; none, or an older node's row, is nil. The note names them.
    @Test func alsoOpenInDecodesAndIsNamed() throws {
        let both = try Self.session(#","pane_id":"orca:t1","also_open_in":["herdr","herdr-core"]"#)
        #expect(both.alsoOpenIn == ["herdr", "herdr-core"])
        #expect(try Self.session(#","also_open_in":[]"#).alsoOpenIn == nil)
        #expect(try Self.session("").alsoOpenIn == nil)
        let text = AlsoOpenNote.text(both.alsoOpenIn ?? [])
        #expect(text.contains("herdr") && text.contains("Herdr App") && !text.contains("herdr-core"))
        #expect(try JSON.decoder.decode(Session.self, from: JSON.encoder.encode(both)).alsoOpenIn == both.alsoOpenIn)
    }

    /// The empty machine page names the engine new Agents start in: its own, a set's default, herdr with none.
    @Test func theEmptyMachinePageNamesItsEngine() throws {
        func machine(_ extra: String) throws -> Machine {
            try JSON.decoder.decode(Machine.self, from: Data(#"{"id":"m","name":"Mac","kind":"ssh","online":true\#(extra)}"#.utf8))
        }
        #expect(try machine(#","engine":"orca","engine_hosts":["orca"],"engine_default":"orca""#).startEngineName == "Orca")
        #expect(try machine(#","engine":"herdr","engine_hosts":["herdr","orca","paseo"],"engine_default":"orca""#).startEngineName == "Orca")
        #expect(try machine(#","engine":"herdr","engine_hosts":[]"#).startEngineName == "herdr")
        #expect(try machine("").startEngineName == "herdr", "an older hub: its engine")
        #expect(MachineSpacesView.startHint(try machine(#","engine":"orca""#)).contains("Orca"))
        #expect(MachineSpacesView.startHint(nil).contains("herdr"))
    }

    /// An Orca chat offers what its row lists (#17046, #17548): a Codex chat with no plan lists no Plan, one with plan
    /// lists it; a Claude chat keeps Claude Code's modes, Allow Everything included at any time.
    @Test func anOrcaChatOffersWhatItsRowReports() throws {
        let chat = #","agent":"codex","source_kind":"runtime","source_instance_id":"orca","space_kind":"orca""#
        let codex = try Self.session(chat + #","capabilities":{"read":true,"send":true,"modes":false,"permission_modes":["default","auto","bypassPermissions"]}"#)
        #expect(codex.listedModes == ["default", "auto", "bypassPermissions"])
        #expect(!SessionModes.menuOptions(codex).map(\.id).contains("plan"))
        let planning = try Self.session(chat + #","capabilities":{"read":true,"send":true,"modes":false,"permission_modes":["default","plan","auto","bypassPermissions"]}"#)
        #expect(SessionModes.menuOptions(planning).map(\.id).contains("plan"))
        let claude = try Self.session(#","agent":"claude","source_kind":"runtime","source_instance_id":"orca","bypass_available":true,"capabilities":{"read":true,"send":true,"modes":true}"#)
        #expect(claude.listedModes == nil)
        #expect(SessionModes.switchableModes(claude).map(\.id).contains("bypassPermissions"))
    }
}
