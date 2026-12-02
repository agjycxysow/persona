import Foundation
import Testing
@testable import Persona
import PersonaWire

/// A Linux computer's own desktop over VNC (#18142): what the machine list says of it, the machine page's decision to
/// offer VNC, the port the live screen's relay opens, and the sign-in form, with a Mac's behavior unchanged.
@MainActor
struct LinuxDesktopVNCTests {
    private func machine(online: Bool = true, os: String = "linux", _ extra: String = "") throws -> Machine {
        try JSON.decoder.decode(Machine.self, from: Data("{\"id\":\"box\",\"name\":\"Box\",\"kind\":\"link\",\"os\":\"\(os)\",\"online\":\(online)\(extra)}".utf8))
    }

    @Test func theMachineListCarriesTheHandshakeAndPort() throws {
        let m = try machine(#","desktop":{"vnc":true,"port":5901,"version":"RFB 003.008","security_types":[19,2]}"#)
        let d = try #require(m.desktop)
        #expect(d.vnc && d.port == 5901 && d.vncPort == 5901 && d.version == "RFB 003.008" && d.securityTypes == [19, 2])
        #expect(m.computer == nil && m.browser == nil, "nothing Mac-specific comes with it")
        #expect(AppModel.showsDesktop(m) && AppModel.showsScreen(m))
        #expect(!AppModel.advertisesVideo(m), "no video channel, so no Picture switcher")

        #expect(try machine().desktop == nil, "an older hub, or the module off: none")
        #expect(try machine(#","desktop":{"vnc":true}"#).desktop?.vncPort == 5900, "no port from the node: the default")
        #expect(try machine(#","desktop":{"vnc":true,"port":70000}"#).desktop?.vncPort == 5900, "not a port: the default")
        #expect(try machine(#","desktop":{"vnc":true,"port":15900}"#).desktop?.vncPort == 15900, "a configured non-default port")
    }

    @Test func vncIsOfferedOnlyForAnOnlineComputerWhoseServerAnswersWhileTheModuleIsOn() {
        let tiger = MachineDesktop(vnc: true, port: 5901, version: "RFB 003.008", securityTypes: [19, 2])
        #expect(DesktopSection.entry(tiger, online: true, screenModule: true) == .vnc(port: 5901))
        #expect(DesktopSection.entry(MachineDesktop(vnc: true, port: 15900, securityTypes: [2]), online: true, screenModule: true) == .vnc(port: 15900))
        #expect(DesktopSection.entry(MachineDesktop(vnc: true), online: true, screenModule: true) == .vnc(port: 5900),
                "no types read (a refusal): the live screen explains it")
        #expect(DesktopSection.entry(tiger, online: false, screenModule: true) == .hidden, "offline: nothing")
        #expect(DesktopSection.entry(tiger, online: true, screenModule: false) == .hidden, "the module off: nothing")
        #expect(DesktopSection.entry(nil, online: true, screenModule: true) == .hidden, "not reported: nothing")
        #expect(DesktopSection.entry(MachineDesktop(), online: true, screenModule: true) == .noServer, "no server: how to set one up, no button")
        #expect(DesktopSection.entry(MachineDesktop(vnc: true, securityTypes: [18, 16]), online: true, screenModule: true) == .unsupported,
                "only sign-ins the client can't do: a line, no button")
    }

    @Test func theLiveScreenFollowsTheReportedPortAndAMacKeeps5900() throws {
        let linux = try machine(#","desktop":{"vnc":true,"port":5901,"security_types":[2]}"#)
        let offline = try machine(online: false, #","desktop":{"vnc":true,"port":5901}"#)
        let silent = try machine(#","desktop":{"vnc":false}"#)
        #expect(!AppModel.showsDesktop(offline) && !AppModel.showsScreen(offline))
        #expect(!AppModel.showsDesktop(silent) && !AppModel.showsScreen(silent))
        let mac = try machine(os: "darwin", #","computer":{"enabled":true,"screen_sharing":true}"#)
        #expect(AppModel.showsScreen(mac) && !AppModel.showsDesktop(mac), "a Mac's live screen as before")
        let macOff = try machine(os: "darwin", #","computer":{"enabled":false,"screen_sharing":true}"#)
        #expect(!AppModel.showsScreen(macOff))

        let model = AppModel()
        model.replaceMachines("", [linux])
        #expect(model.screenPort(MachineRef(id: "box")) == 5901)
        var macBox = mac
        macBox.id = "box"
        model.replaceMachines("", [macBox])
        #expect(model.screenPort(MachineRef(id: "box")) == 5900, "a Mac's Screen Sharing")
        #expect(RFBWebSocket.path(machine: "box", port: 5901) == "/api/v1/machines/box/ports/5901/connect")
        #expect(RFBWebSocket.path(machine: "macbook", port: 5900) == "/api/v1/machines/macbook/ports/5900/connect")
    }

    @Test func theSignInFormAsksALinuxDesktopForItsVNCPasswordOnly() {
        #expect(VNCSignIn.canConnect(account: "", password: "pw", desktop: true), "VNC Authentication: a password only")
        #expect(!VNCSignIn.canConnect(account: "", password: "pw", desktop: false), "a Mac still needs its account")
        #expect(!VNCSignIn.canConnect(account: "me", password: "", desktop: true))
        #expect(VNCSignIn.canConnect(account: "me", password: "pw", desktop: false))
        #expect(VNCPage.account("/home/alice") == "alice" && VNCPage.account("/Users/alice") == "alice" && VNCPage.account("/root") == "")
    }
}
