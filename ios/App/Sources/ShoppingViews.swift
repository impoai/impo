import SwiftUI
import InstantClient

struct ProductResultsView: View {
    let messageID: String
    let selections: [ProductSelection]

    var body: some View {
        ForEach(selections) { selection in
            ProductSelectionView(messageID: messageID, selection: selection)
        }
    }
}

private struct ProductSelectionView: View {
    let messageID: String
    let selection: ProductSelection
    @Environment(AppModel.self) private var model
    @State private var products: [ShoppingProduct] = []
    @State private var loading = true
    @State private var failed = false
    @State private var retry = 0
    @State private var detail: ShoppingProduct?

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            HStack {
                ImpoLabel(String(localized: "Products"), icon: "bag").font(AppFont.bodySmall.weight(.semibold))
                Spacer()
                Text("Shopify Catalog").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
            }.foregroundStyle(InstantStyle.forest)
            if loading {
                HStack(spacing: AppSpace.s2) { ProgressView(); Text("Getting current products…") }
                    .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).padding(.vertical, AppSpace.s5)
            } else if failed {
                Text("Product information is temporarily unavailable.").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                Button("Try again") { retry += 1 }.frame(minHeight: 44).tint(InstantStyle.forest)
            } else if products.isEmpty {
                Text("No current products match this selection and budget. Ask Impo to search again.")
                    .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
            } else {
                ShoppingCards(products: products) { detail = $0 }
                Text("Current catalog prices. Shipping and taxes may vary.")
                    .font(AppFont.meta).foregroundStyle(InstantStyle.muted)
            }
        }.frame(minHeight: loading || !products.isEmpty ? 440 : nil, alignment: .top)
        .padding(.vertical, AppSpace.s3)
        .accessibilityElement(children: .contain).accessibilityIdentifier("shopping.results")
        .preference(key: ConversationLayoutRevisionKey.self, value: loading ? [:] : [selection.id: products.count])
        .task(id: "\(model.listeningScope ?? "")|\(selection.id)|\(retry)") {
            detail = nil; products = []; loading = true; failed = false
            do { products = try await model.shoppingProducts(messageID: messageID, selectionID: selection.id).products; loading = false }
            catch is CancellationError { }
            catch { if !Task.isCancelled { loading = false; failed = true } }
        }
        .sheet(item: $detail) { product in
            ProductDetailView(messageID: messageID, selectionID: selection.id, initial: product)
        }
    }
}

struct ShoppingCards: View {
    let products: [ShoppingProduct]
    let select: (ShoppingProduct) -> Void
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        ScrollView(.horizontal) {
            HStack(alignment: .top, spacing: AppSpace.s3) {
                ForEach(products) { product in
                    Button { select(product) } label: {
                        VStack(alignment: .leading, spacing: AppSpace.s2) {
                            ProductImage(url: product.image).frame(height: 180)
                                .frame(maxWidth: .infinity).background(InstantStyle.paperElevated).clipShape(RoundedRectangle(cornerRadius: AppRadii.xl, style: .continuous))
                                .overlay(RoundedRectangle(cornerRadius: AppRadii.xl, style: .continuous).strokeBorder(InstantStyle.border, lineWidth: 1))
                            Text(product.merchant).font(AppFont.meta.weight(.medium)).foregroundStyle(InstantStyle.muted).lineLimit(2)
                            Text(product.title).font(AppFont.h3.weight(.medium)).foregroundStyle(InstantStyle.ink)
                                .lineLimit(3).fixedSize(horizontal: false, vertical: true)
                            Text(product.price?.formatted ?? String(localized: "See current price")).font(AppFont.body.weight(.semibold)).foregroundStyle(InstantStyle.forest)
                            HStack(spacing: AppSpace.s1) {
                                Text(product.available == false ? String(localized: "Currently unavailable") : String(localized: "View details"))
                                ImpoIcon("arrow.right", size: 11)
                            }.font(AppFont.scaled(13)).foregroundStyle(InstantStyle.muted).frame(minHeight: 30)
                        }.frame(width: typeSize.isAccessibilitySize ? 280 : 224, alignment: .leading)
                            .multilineTextAlignment(.leading).contentShape(Rectangle())
                    }.buttonStyle(.plain).accessibilityIdentifier("shopping.product")
                        .accessibilityLabel("\(product.title), \(product.merchant), \(product.price?.formatted ?? String(localized: "Price unavailable"))")
                        .accessibilityHint("Shows product details")
                }
            }.padding(.bottom, AppSpace.s1)
        }.scrollIndicators(.hidden)
    }
}

private struct ProductImage: View {
    let url: URL?
    @State private var image: UIImage?
    // Merchant images are displayed from the source without a disk or shared HTTP cache.
    private static let session = URLSession(configuration: .ephemeral)
    var body: some View {
        Group {
            if let image { Image(uiImage: image).resizable().scaledToFit() }
            else { ImpoIcon("bag", size: 32).foregroundStyle(InstantStyle.muted.opacity(0.6)).frame(maxWidth: .infinity, maxHeight: .infinity) }
        }.accessibilityHidden(true).task(id: url) {
            image = nil
            guard let url else { return }
            var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 15)
            request.setValue("no-cache", forHTTPHeaderField: "Cache-Control")
            guard let (data, response) = try? await Self.session.impoData(for: request, template: "/product-images/{id}"), !Task.isCancelled,
                  (response as? HTTPURLResponse)?.statusCode == 200, data.count < 8_000_000,
                  // About three pixels per point of a phone-wide detail image; the full photo can be thousands of pixels wide.
                  let decoded = try? await DeliveredImageDecoder.load(data, maximumPixels: 1200), !Task.isCancelled else { return }
            image = decoded
        }
    }
}

private struct ProductDetailView: View {
    let messageID: String
    let selectionID: String
    let initial: ShoppingProduct
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL
    @State private var current: ShoppingProduct?
    @State private var notice: String?
    @State private var expandedDescription = false
    private var product: ShoppingProduct { current ?? initial }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: AppSpace.s4) {
                    ProductImage(url: product.image).frame(height: 285).frame(maxWidth: .infinity)
                    Text(product.merchant).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                    Text(product.title).font(AppFont.h1).foregroundStyle(InstantStyle.ink)
                    Text(product.price?.formatted ?? String(localized: "Price unavailable")).font(AppFont.h2.weight(.semibold)).foregroundStyle(InstantStyle.forest)
                    if product.available == false { Text("Currently unavailable").foregroundStyle(InstantStyle.muted) }
                    ForEach(product.options, id: \.name) { option in
                        VStack(alignment: .leading, spacing: AppSpace.s1) {
                            Text(option.name).font(AppFont.bodySmall.weight(.semibold))
                            Text(option.values.joined(separator: " · ")).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                        }
                    }
                    if let description = product.description, !description.isEmpty {
                        let collapsible = description.count > 320
                        VStack(alignment: .leading, spacing: AppSpace.s2) {
                            Text("About this product").font(AppFont.h3).foregroundStyle(InstantStyle.ink)
                            Text(description).font(AppFont.body).foregroundStyle(InstantStyle.ink)
                                .lineLimit(expandedDescription || !collapsible ? nil : 6)
                                .fixedSize(horizontal: false, vertical: true).textSelection(.enabled)
                            if collapsible {
                                Button(expandedDescription ? String(localized: "Show less") : String(localized: "Read full description")) {
                                    expandedDescription.toggle()
                                }.font(AppFont.ui.weight(.semibold)).foregroundStyle(InstantStyle.forest)
                                    .frame(minHeight: 44).buttonStyle(.plain).accessibilityIdentifier("shopping.description.toggle")
                            }
                        }
                    }
                    if let notice { Text(notice).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted) }
                }.padding(AppSpace.s5)
            }.background(InstantStyle.paper).navigationTitle("Product details").navigationBarTitleDisplayMode(.inline)
                .safeAreaInset(edge: .bottom, spacing: 0) { storeAction }
                .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        }.task(id: model.listeningScope) {
            do {
                let result = try await model.shoppingProducts(messageID: messageID, selectionID: selectionID, productID: initial.id)
                current = result.products.first
                if current == nil { notice = String(localized: "This product is no longer available within this selection and budget.") }
            } catch is CancellationError { }
            catch { if !Task.isCancelled { notice = String(localized: "Couldn't refresh details. Open the store to check availability.") } }
        }
    }

    private var storeAction: some View {
        VStack(spacing: AppSpace.s2) {
            if let url = product.merchantURL {
                Button { openURL(url) { if !$0 { notice = String(localized: "Couldn't open the store. Try again.") } } } label: {
                    ImpoLabel(String(localized: "View at \(product.merchant)"), icon: "arrow.up.right")
                }.buttonStyle(PrimaryButtonStyle()).accessibilityIdentifier("shopping.openStore")
            }
            Text("From Shopify Catalog. Confirm options, shipping and the final price with the store.")
                .font(AppFont.meta).foregroundStyle(InstantStyle.muted).multilineTextAlignment(.center)
        }.padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s3).padding(.bottom, AppSpace.s3)
            .background(InstantStyle.paper)
            .overlay(alignment: .top) { Rectangle().fill(InstantStyle.border.opacity(0.5)).frame(height: 0.5) }
    }
}

#if DEBUG
struct ShoppingFixture: View {
    @State private var selected: ShoppingProduct?
    private var products: [ShoppingProduct] {
        let json = """
        [{"id":"gid://shopify/p/test","title":"Everyday Commuter Backpack","merchant":"Example Outdoor","url":"https://example.com/backpack","price":{"amount":8900,"currency":"USD","formatted":"USD 89.00"},"available":true,"description":"Made for the daily commute, this backpack keeps everyday essentials organized in a compact shape. The padded shoulder straps and lightweight body are designed for comfortable travel on foot or by train.\\n\\nA padded compartment holds your laptop, while smaller pockets keep keys, cables and travel documents easy to find. Side pockets provide room for a water bottle or a compact umbrella.\\n\\nThe main compartment opens wide for packing. Check the merchant page for exact dimensions, material care and device compatibility before choosing your size. Product photographs may show accessories that are sold separately.\\n\\nAvailable colors and stock can change. The store provides current shipping destinations, delivery estimates and its return policy at the time of purchase.","options":[{"name":"Capacity","values":["20 L","25 L"]}]},
        {"id":"gid://shopify/p/test2","title":"Compact Travel Pack","merchant":"Example Supply","url":"https://example.com/pack","price":{"amount":12500,"currency":"JPY","formatted":"JPY 12,500"},"available":true,"options":[]}]
        """
        return (try? JSONDecoder().decode([ShoppingProduct].self, from: Data(json.utf8))) ?? []
    }
    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s5) {
            Text("A little lighter, every day.").font(AppFont.h1)
            Text("Two options for your daily commute.").foregroundStyle(InstantStyle.muted)
            ShoppingCards(products: products) { selected = $0 }
            Spacer()
        }.padding(AppSpace.s5).background(InstantStyle.paper)
            .sheet(item: $selected) { product in
                ProductDetailView(messageID: "fixture", selectionID: "fixture", initial: product)
            }
    }
}
#endif
