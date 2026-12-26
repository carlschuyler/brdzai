# brdzai

[![Live demo](https://img.shields.io/badge/demo-live-brightgreen)](https://carlschuyler.com/go/brdzai)
![License: MIT](https://img.shields.io/badge/license-MIT-blue)
![Kotlin](https://img.shields.io/badge/Kotlin-7F52FF?logo=kotlin&logoColor=white)
![Ktor](https://img.shields.io/badge/Ktor-087CFA?logo=ktor&logoColor=white)
![Lucene](https://img.shields.io/badge/Lucene-6D4AFF?logo=apachelucene&logoColor=white)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-4169E1?logo=postgresql&logoColor=white)
![SwiftUI](https://img.shields.io/badge/SwiftUI-F05138?logo=swift&logoColor=white)
![TypeScript](https://img.shields.io/badge/TypeScript-3178C6?logo=typescript&logoColor=white)

A chat-style finder for my films. Ask for a title or a series ("the James Bond movies") and
brdzai answers with cards: whether I have it and where (which shelf, which store), whether it's
on a wish list, and a poster. What it doesn't know it looks up online, and offers to add to a
wish list.

Its catalog comes from the lists in [Morsor](https://github.com/carlschuyler/morsor), and you
sign in with your Morsor account. It runs as a web page, a terminal chat, and iPhone and Mac apps.

The demo is the web page, on Morsor's made-up demo lists, and can't change them. Sorry: the iOS
app is only sideloaded for now, so there's no demo of it yet.

## More

- [Developers](docs/DEVELOPERS.md): layout, running it, tests, importing, deploying
- [Apple apps](docs/APPLE.md): building and installing the iPhone and Mac apps
- [API](api/openapi.yaml): the OpenAPI contract the server and clients follow
- [License](LICENSE) (MIT)
