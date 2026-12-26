import XCTest
@testable import BrdzaiKit

final class WireTests: XCTestCase {
    private func part(_ json: String) throws -> MessagePart {
        try JSONDecoder().decode(MessagePart.self, from: Data(json.utf8))
    }

    func testSignIn() throws {
        let body = String(decoding: try JSONEncoder().encode(SignInRequest(username: "a@example.com", password: "pw", device: "brdzai on iPhone")), as: UTF8.self)
        XCTAssertTrue(body.contains(#""username":"a@example.com""#) && body.contains(#""device":"brdzai on iPhone""#))
        XCTAssertEqual(try JSONDecoder().decode(SignInResponse.self, from: Data(#"{"token":"t1","username":"a@example.com"}"#.utf8)),
                       SignInResponse(token: "t1", username: "a@example.com"))
    }

    func testTextPart() throws {
        XCTAssertEqual(try part(#"{"type":"text","text":"Not in your catalog."}"#), .text(TextPart(text: "Not in your catalog.")))
    }

    func testCardWithDefaultsLeftOut() throws {
        // As the server sends it: nulls, empty collections and false left out.
        guard case .card(let c) = try part(#"{"type":"card","workId":"42","kind":"movie","title":"Dune","year":2021,"#
            + #""imageUrl":"https://image.tmdb.org/t/p/w500/d.jpg","thumbUrl":"https://image.tmdb.org/t/p/w342/d.jpg","#
            + #""actions":[{"id":"add:vids-wishlist:42","label":"Add to Vids wish list","isDefault":true},"#
            + #"{"id":"open-imdb","label":"IMDb","url":"https://www.imdb.com/title/tt1160419/"}]}"#) else { return XCTFail() }
        XCTAssertEqual(c.title, "Dune")
        XCTAssertEqual(c.year, 2021)
        XCTAssertEqual(c.thumbUrl, "https://image.tmdb.org/t/p/w342/d.jpg")
        XCTAssertEqual(c.facts, [:])
        XCTAssertEqual(c.notes, [])
        XCTAssertEqual(c.actions.map(\.isDefault), [true, false])
        XCTAssertEqual(c.actions[1].url, "https://www.imdb.com/title/tt1160419/")
    }

    func testChoicesAndMedia() throws {
        guard case .choices(let ch) = try part(#"{"type":"choices","prompt":"Which one?","options":["#
            + #"{"type":"card","workId":"1","kind":"movie","title":"Dune","year":1984,"actions":[{"id":"show:1","label":"Show","isDefault":true}]}]}"#)
        else { return XCTFail() }
        XCTAssertEqual(ch.options.single?.actions.single?.id, "show:1")
        guard case .media(let m) = try part(#"{"type":"media","fileId":"7","title":"The Beast","streamUrl":"/media/7?exp=1&sig=x","downloadUrl":"/media/7/download?exp=1&sig=x","sizeBytes":1000}"#)
        else { return XCTFail() }
        XCTAssertEqual(m.sizeBytes, 1000)
    }

    func testUnknownPartTypeIsKeptNotFatal() throws {
        XCTAssertEqual(try part(#"{"type":"map","lat":1}"#), .unknown("map"))
    }

    func testActionResultAndRequest() throws {
        let r = try JSONDecoder().decode(ActionResult.self, from: Data(#"{"ok":false}"#.utf8))
        XCTAssertEqual(r.parts.count, 0)
        let body = String(decoding: try JSONEncoder().encode(ActionRequest(input: nil, imageSize: 450)), as: UTF8.self)
        XCTAssertEqual(body, #"{"imageSize":450}"#)
    }
}

final class SSEParserTests: XCTestCase {
    private func parse(_ lines: [String]) -> [[String]] {
        var out: [[String]] = []
        var p = SSEParser { out.append([$0, $1]) }
        lines.forEach { p.line($0) }
        p.finish()
        return out
    }

    func testBlankLineEndsEvent() {
        XCTAssertEqual(parse(["event: part", "data: {\"a\":1}", "", "event: done", "data: {}", ""]),
                       [["part", "{\"a\":1}"], ["done", "{}"]])
    }

    func testWithoutBlankLines() {
        // URLSession's line sequence drops blank lines: the next event line ends the last event.
        XCTAssertEqual(parse(["event: part", "data: {\"a\":1}", "event: part", "data: x", "data: y", "event: done", "data: {}"]),
                       [["part", "{\"a\":1}"], ["part", "x\ny"], ["done", "{}"]])
    }

    func testCarriageReturnsAndComments() {
        XCTAssertEqual(parse([": hi", "event: done\r", "data: {}\r", "\r"]), [["done", "{}"]])
    }
}

extension Array {
    var single: Element? { count == 1 ? first : nil }
}
