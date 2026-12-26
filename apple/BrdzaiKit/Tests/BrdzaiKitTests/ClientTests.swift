import Foundation
import XCTest
@testable import BrdzaiKit

/** Answers every request with a fixed status and body. */
final class StubProtocol: URLProtocol, @unchecked Sendable {
    nonisolated(unsafe) static var status = 200
    nonisolated(unsafe) static var body = Data()

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        let response = HTTPURLResponse(url: request.url!, statusCode: Self.status, httpVersion: nil, headerFields: nil)!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Self.body)
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}

final class ClientTests: XCTestCase {
    let session: URLSession = {
        let c = URLSessionConfiguration.ephemeral
        c.protocolClasses = [StubProtocol.self]
        return URLSession(configuration: c)
    }()
    let url = URL(string: "https://example.test")!

    func signInError(status: Int, body: String) async -> String? {
        StubProtocol.status = status
        StubProtocol.body = Data(body.utf8)
        do {
            _ = try await BrdzaiClient.signIn(baseURL: url, username: "u", password: "p", device: nil, session: session)
            return nil
        } catch { return error.localizedDescription }
    }

    func testAWebPageIsNotBrdzai() async {
        let page = await signInError(status: 200, body: "<!doctype html><html></html>")
        XCTAssertEqual(page, "That address isn't a brdzai server.")
        let notFound = await signInError(status: 404, body: "Not Found")
        XCTAssertEqual(notFound, "That address isn't a brdzai server.")
    }

    func testBrdzaiRefusalKeepsItsMessage() async {
        let refused = await signInError(status: 401, body: #"{"message":"Wrong username or password."}"#)
        XCTAssertEqual(refused, "Wrong username or password.")
    }

    func testMeFromSomethingElseIsNotBrdzai() async {
        StubProtocol.status = 200
        StubProtocol.body = Data("<html></html>".utf8)
        do {
            _ = try await BrdzaiClient(baseURL: url, token: "t", session: session).me()
            XCTFail("expected an error")
        } catch {
            XCTAssertEqual(error.localizedDescription, "That address isn't a brdzai server.")
        }
    }
}
