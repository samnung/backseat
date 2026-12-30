import SwiftUI
import Remote

struct ComposeView: UIViewControllerRepresentable {
    @Binding var watching: Bool

    func makeUIViewController(context: Context) -> UIViewController {
        MainViewControllerKt.MainViewController(secrets: KeychainSecretStore(), onWatching: { watching = $0.boolValue })
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}

struct ContentView: View {
    /// A video of this phone is open, likely in the hands of a child.
    @State private var watching = false

    var body: some View {
        ComposeView(watching: $watching)
            .ignoresSafeArea(.all)
            .ignoresSafeArea(.keyboard)
            .background(Color("LaunchBackground"))
            .statusBarHidden(watching)
            // The first swipe from an edge only shows the bar at the bottom; it takes a second one to leave
            // the app. More than that no app may ask for. (Hiding that bar would turn this off.)
            .defersSystemGestures(on: watching ? .all : [])
    }
}
