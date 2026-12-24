import Foundation

/// The clock and everything that waits. Behind a protocol so that a test can let twenty seconds, or
/// a night, go by at once.
@MainActor
public protocol Timers: AnyObject {
    var now: Date { get }
    /// Runs once, after a while.
    @discardableResult func after(_ delay: Duration, _ run: @escaping @MainActor () -> Void) -> Waiting
    /// Runs again and again, the first time after one interval.
    @discardableResult func every(_ interval: Duration, _ run: @escaping @MainActor () -> Void) -> Waiting
}

extension Timers {
    /// Until it is done, but no longer than this. What was waited for goes on.
    func wait(for task: Task<Void, Never>, atMost patience: Duration) async {
        await withCheckedContinuation { continuation in
            var waiting: CheckedContinuation<Void, Never>? = continuation
            func goOn() {
                waiting?.resume()
                waiting = nil
            }
            let end = after(patience) { goOn() }
            Task {
                await task.value
                end.cancel()
                goOn()
            }
        }
    }
}

/// Something that is going to happen, unless it is cancelled. Cancelling twice is fine.
@MainActor
public final class Waiting {
    private var onCancel: (@MainActor () -> Void)?

    public init(_ onCancel: @escaping @MainActor () -> Void) {
        self.onCancel = onCancel
    }

    public func cancel() {
        onCancel?()
        onCancel = nil
    }
}

@MainActor
public final class SystemTimers: Timers {
    public init() {}

    public var now: Date { Date() }

    @discardableResult
    public func after(_ delay: Duration, _ run: @escaping @MainActor () -> Void) -> Waiting {
        let task = Task { @MainActor in
            try? await Task.sleep(for: delay)
            if !Task.isCancelled { run() }
        }
        return Waiting { task.cancel() }
    }

    @discardableResult
    public func every(_ interval: Duration, _ run: @escaping @MainActor () -> Void) -> Waiting {
        let task = Task { @MainActor in
            while true {
                try? await Task.sleep(for: interval)
                if Task.isCancelled { return }
                run()
            }
        }
        return Waiting { task.cancel() }
    }
}

/// A request somebody can stop waiting for. Once aborted, its answer counts for nothing, even when
/// it is already on its way back.
@MainActor
final class Abort {
    private(set) var aborted = false
    var task: Task<Void, Never>?

    func abort() {
        aborted = true
        task?.cancel()
    }
}
