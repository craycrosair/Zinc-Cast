import Foundation

// Platform-independent service interfaces ("ports"). The iOS app implements them with adapters (Rust engine via
// UniFFI, Google Cast SDK, AVFoundation); tests implement them with fakes.
//
// Cancellation rule: the UniFFI 0.32.2 Swift bindings do NOT cancel the Rust future when the calling Swift Task
// is cancelled. Cancelling a Task alone must never be relied on to stop core work. Therefore:
// - Unbounded or long operations (playlist download, discovery, status streams, sessions) have an explicit
//   `cancel()`, `stopDiscovery()` or `end()`.
// - The remaining async calls (`connect`, `load`, `send`, `requestStatus`, `addReceiver`) cannot be aborted
//   mid-flight. Each is bounded by the core's own network timeouts (zinc-core net/http.rs: connect 3 s,
//   description 5 s, SOAP 7 s, SetAVTransportURI 20 s; the Cast SDK has its own). A caller that loses interest
//   (sheet dismissed) must discard the late result, and `end()` a session that arrives after dismissal.

/// A failure reported by the shared core or a casting SDK, in a UI-presentable form.
public struct CoreFailure: Error, Equatable, Sendable {
    /// Stable machine code (from the Rust `error_code`, or an adapter-defined code).
    public var code: String
    /// Message safe to show and log: contains no URLs with credentials, tokens or file paths.
    public var message: String

    public init(code: String, message: String) {
        self.code = code
        self.message = message
    }
}

// MARK: Live TV

/// A running playlist download. Wraps the Rust `PlaylistFetch` object.
public protocol PlaylistFetchHandle: Sendable {
    /// Latest progress; cheap, non-blocking.
    func progress() -> PlaylistFetchProgress
    /// Aborts the download. Idempotent. `result()` then throws.
    func cancel()
    /// Waits for the outcome. Cancelling the awaiting Task does not abort the download: call `cancel()`.
    func result() async throws -> PlaylistFetchResult
}

public protocol PlaylistService: Sendable {
    /// Parses playlist text from an imported file (size and count limits are enforced by the core).
    func parse(text: String) throws -> LivePlaylist
    /// Starts a download from a public https URL under the core's network policy (redirect and target
    /// re-validation, size limits). Pass saved validators to allow a 304.
    func startFetch(url: String, validators: PlaylistCacheValidators?) throws -> any PlaylistFetchHandle
}

// MARK: Casting

/// A receiver found by discovery or added by hand.
public struct ReceiverSummary: Identifiable, Equatable, Hashable, Sendable {
    public var id: String
    public var name: String
    public var protocolKind: CastProtocolKind
    public var model: String?
    /// True when added by hand (DLNA manual pairing).
    public var isManual: Bool

    public init(id: String, name: String, protocolKind: CastProtocolKind, model: String? = nil, isManual: Bool = false) {
        self.id = id
        self.name = name
        self.protocolKind = protocolKind
        self.model = model
        self.isManual = isManual
    }
}

/// What to play on the receiver.
public enum CastMedia: Equatable, Sendable {
    /// A URL the receiver fetches itself (web video, Live TV). Survives the app going to the background.
    case remote(url: String, title: String?, mimeType: String?, headers: StreamHeaderSet?)
    /// A file on this phone, served to the receiver by the core's local media server. Stops when iOS suspends
    /// the app, so the UI keeps the user informed while casting a local file.
    case localFile(bookmark: Data, displayName: String, mimeType: String?)
}

/// An active connection to one receiver. The receiver is authoritative: feed `statusUpdates()` into a
/// `RemoteSessionState` and send only the commands it returns.
public protocol CastSession: Sendable {
    var receiver: ReceiverSummary { get }
    var capabilities: ReceiverCapabilities { get }
    func load(_ media: CastMedia, startPositionMs: Int64) async throws
    func send(_ command: RemoteCommand) async throws
    /// One explicit status request (polling, or re-sync after reconnect).
    func requestStatus() async throws -> ReceiverStatus
    /// Status reports pushed by the receiver (or produced by the adapter's poller). Finishes when the session
    /// ends. Ending the consuming Task does not stop the source: call `end()`.
    func statusUpdates() -> AsyncStream<ReceiverStatus>
    /// Connection changes (reconnecting, lost).
    func connectionUpdates() -> AsyncStream<RemoteConnection>
    /// Stops local sharing for this session, unsubscribes and disconnects. Idempotent.
    func end() async
}

public protocol CastDiscovery: Sendable {
    var protocolKind: CastProtocolKind { get }
    /// Whether automatic discovery can run on this device. For DLNA on iOS this depends on the multicast
    /// entitlement; when false the UI offers manual pairing only (never a scan that silently finds nothing).
    var isAutomaticDiscoveryAvailable: Bool { get }
    func startDiscovery()
    /// Idempotent.
    func stopDiscovery()
    /// Current receiver list after every change. Finishes after `stopDiscovery()`.
    func receiverUpdates() -> AsyncStream<[ReceiverSummary]>
    /// Not abortable mid-flight (see the cancellation rule above): if the user cancels, discard the result and
    /// call `end()` on a session that still arrives.
    func connect(to receiver: ReceiverSummary) async throws -> any CastSession
}

/// DLNA manual pairing (no multicast needed).
public protocol ManualReceiverPairing: Sendable {
    /// Validates and adds a receiver by its device-description URL. Input is pre-checked with
    /// `ManualReceiverAddress`; the core validates again and is the authority.
    /// Bounded by the core's description-fetch timeout; not abortable mid-flight.
    func addReceiver(descriptionURL: String) async throws -> ReceiverSummary
}

// MARK: Storage

/// Persistence for small app state (queues, resume points, options, saved playlists).
public protocol KeyValueStore: Sendable {
    func load<Value: Decodable>(_ type: Value.Type, key: StoreKey) throws -> Value?
    func save<Value: Encodable>(_ value: Value, key: StoreKey) throws
    func remove(key: StoreKey) throws
}
