#if os(iOS)
import Foundation
import simd

final class GNMFit {
    private static let anchors = [
         245,246,613,60,445,59,444,242,610,26,241,609,412,240,446,61,434,49,7,46,431,4,405,19,
         3,197,568,538,167,5,539,168,0,436,51,569,198,186,557,58,15,430,45,443,401,27,413,182,
         553,452,68,20,40,466,83,425,406,1,196,567,520,149,78,8,213,67,16,199,570,181,552,185
    ]
    private let points: [SIMD4<Double>]
    private let lower: [Int]
    private let jaw: Bool
    private var filtered: Double?

    init(_ basis: Data, action: String) {
        let values = basis.withUnsafeBytes { Array($0.bindMemory(to: Float.self)) }
        let points = (0..<(33 * 729)).map { i -> SIMD4<Double> in
            let xyz = SIMD3<Double>(Double(values[i*3]), Double(values[i*3+1]), Double(values[i*3+2])) * 1000
            if i < 729 { return SIMD4(xyz - SIMD3(0,290,110),1) }
            return SIMD4(xyz,0)
        }
        self.points = points
        lower = (0..<729).filter { points[$0].y < -31 && points[$0].z > -16 }
        jaw = action == "jaw"
    }

    func read(_ xy: UnsafePointer<Float>, _ logVariance: UnsafePointer<Float>) -> Double? {
        func decode(_ n: Float) -> Double {
            let v = Double(n)
            let raw = abs(v) <= 1 ? v : (v < 0 ? -1.0 : 1.0) / (2 - min(abs(v),1.9999999))
            return (raw+1)*223.5
        }
        for i in 0..<729 where !xy[2*i].isFinite || !xy[2*i+1].isFinite || !logVariance[i].isFinite {
            filtered = nil
            return nil
        }
        let coords = (0..<729).map { SIMD2(decode(xy[2*$0]), decode(xy[2*$0+1])) }
        let variance = (0..<729).map { exp(Double(logVariance[$0])) * 50176 }
        guard let value = fit(coords, variance), value.isFinite else { filtered = nil; return nil }
        let next = (filtered ?? value)*0.42 + value*0.58
        filtered = next
        return (next*32).rounded()/32
    }

    private func fit(_ coords: [SIMD2<Double>], _ variance: [Double]) -> Double? {
        var gram = simd_double4x4(diagonal: .zero)
        var x = SIMD4<Double>.zero, y = x
        var good = 0
        for i in Self.anchors {
            let c = coords[i], v = variance[i]
            guard (0..<448).contains(c.x), (0..<448).contains(c.y), v >= 0, v < 144 else { continue }
            let p = points[i], weighted = p / (9+v)
            for j in 0..<4 { gram[j] += weighted * p[j] }
            x += weighted * c.x
            y += weighted * c.y
            good += 1
        }
        guard good >= 34, gram.determinant > 1e-6 else { return nil }
        let inverse = gram.inverse
        let u = inverse*x, v = inverse*y
        let sx = simd_length(SIMD3(u.x,u.y,u.z)), sy = simd_length(SIMD3(v.x,v.y,v.z))
        guard sx > 0.6, sx < 3.8, sy > sx*0.62, sy < sx*1.5,
              v.y < -0.45*sy, abs(u.x) > sx*0.45 else { return nil }
        func project(_ point: SIMD4<Double>) -> SIMD2<Double> {
            SIMD2(simd_dot(point,u),simd_dot(point,v))
        }
        var error = 0.0, count = 0
        for i in Self.anchors where variance[i] < 100 {
            error += simd_distance(coords[i],project(points[i]))
            count += 1
        }
        guard count > 28, error < 12*sx*Double(count) else { return nil }
        if !jaw {
            // Keep the same left/right convention as the shared Web pose fit.
            let horizontal = u.x < 0 ? -v.x : v.x
            return min(1,max(-1,-atan2(horizontal,abs(u.x))/0.42))
        }

        let n = lower.count
        var columns = Array(repeating: SIMD2<Double>.zero, count: n*32)
        var residual = Array(repeating: SIMD2<Double>.zero, count: n)
        var coeff = Array(repeating: 0.0, count: 32)
        good = 0
        for (j,i) in lower.enumerated() {
            let weight = sqrt(9/(9+variance[i]))/sx
            if weight*sx > 0.3 { good += 1 }
            residual[j] = (coords[i]-project(points[i]))*weight
            for k in 0..<32 { columns[k*n+j] = project(points[(k+1)*729+i])*weight }
        }
        guard Double(good) >= Double(n)*0.45 else { return nil }
        for _ in 0..<3 {
            for k in 0..<32 {
                var dot = 0.0, norm = 0.0
                for j in 0..<n {
                    let a = columns[k*n+j]
                    dot += simd_dot(residual[j],a)
                    norm += simd_dot(a,a)
                }
                let next = min(4,max(-4,(dot+coeff[k]*norm)/(norm+18)))
                let delta = next-coeff[k]
                for j in 0..<n { residual[j] -= delta*columns[k*n+j] }
                coeff[k] = next
            }
        }
        func vertex(_ index: Int) -> SIMD4<Double> {
            var result = points[index]
            for k in 0..<32 { result += points[(k+1)*729+index]*coeff[k] }
            return result
        }
        var distance = 0.0
        for (a,b) in [(233,226),(234,227),(603,597),(320,311)] {
            distance += simd_distance(vertex(a),vertex(b))
        }
        return min(1,max(0,(distance/4-1.5)/15))
    }
}
#endif
