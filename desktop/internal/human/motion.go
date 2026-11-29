package human

import (
	"encoding/binary"
	"math"
	"math/rand"
	"time"
)

type Vec2 struct {
	X float64
	Y float64
}

func Clamp(v, lo, hi float64) float64 {
	if math.IsNaN(v) || math.IsInf(v, 0) {
		return lo
	}
	if v < lo {
		return lo
	}
	if v > hi {
		return hi
	}
	return v
}

func ClampVec(x, y float64, width, height int) Vec2 {
	maxX := float64(max(0, width-1))
	maxY := float64(max(0, height-1))
	return Vec2{X: Clamp(x, 0, maxX), Y: Clamp(y, 0, maxY)}
}

func EffectiveJitter(human bool, explicit int, defaultHuman int) int {
	if explicit > 0 {
		return min(200, explicit)
	}
	if human {
		return defaultHuman
	}
	return 0
}

func JitterPoint(x, y float64, jitterPx int, width, height int, rng *rand.Rand) Vec2 {
	if jitterPx <= 0 {
		return ClampVec(x, y, width, height)
	}
	if jitterPx > 200 {
		jitterPx = 200
	}
	if rng == nil {
		rng = rand.New(rand.NewSource(time.Now().UnixNano()))
	}
	dx := (rng.Float64()*2 - 1) * float64(jitterPx)
	dy := (rng.Float64()*2 - 1) * float64(jitterPx)
	return ClampVec(x+dx, y+dy, width, height)
}

func HumanDuration(baseMs int, human bool, rng *rand.Rand) int {
	if baseMs < 1 {
		baseMs = 1
	}
	if baseMs > 60_000 {
		baseMs = 60_000
	}
	if !human {
		return baseMs
	}
	if rng == nil {
		rng = rand.New(rand.NewSource(time.Now().UnixNano()))
	}
	if baseMs < 200 {
		low := max(25, int(math.Round(float64(baseMs)*0.75)))
		high := min(180, int(math.Round(float64(baseMs)*1.45))+15)
		if high <= low {
			return low
		}
		return low + rng.Intn(high-low+1)
	}
	low := max(100, int(math.Round(float64(baseMs)*0.88)))
	high := min(60_000, int(math.Round(float64(baseMs)*1.15)))
	if high <= low {
		return low
	}
	return low + rng.Intn(high-low+1)
}

func EaseInOutCubic(t float64) float64 {
	if t <= 0 {
		return 0
	}
	if t >= 1 {
		return 1
	}
	if t < 0.5 {
		return 4 * t * t * t
	}
	f := -2*t + 2
	return 1 - (f*f*f)/2
}

func SampleQuadraticBezier(p0, ctrl, p2 Vec2, steps int, width, height int, eased bool) []Vec2 {
	if steps < 2 {
		steps = 2
	}
	if steps > 128 {
		steps = 128
	}
	out := make([]Vec2, 0, steps+1)
	for i := 0; i <= steps; i++ {
		rawT := float64(i) / float64(steps)
		t := rawT
		if eased {
			t = EaseInOutCubic(rawT)
		}
		inv := 1.0 - t
		x := inv*inv*p0.X + 2*inv*t*ctrl.X + t*t*p2.X
		y := inv*inv*p0.Y + 2*inv*t*ctrl.Y + t*t*p2.Y
		out = append(out, ClampVec(x, y, width, height))
	}
	return out
}

func SampleCatmullRom(points []Vec2, samplesPerSeg int, width, height int) []Vec2 {
	if len(points) == 0 {
		return nil
	}
	if len(points) <= 2 {
		out := make([]Vec2, len(points))
		for i, p := range points {
			out[i] = ClampVec(p.X, p.Y, width, height)
		}
		return out
	}
	if samplesPerSeg < 2 {
		samplesPerSeg = 2
	}
	if samplesPerSeg > 32 {
		samplesPerSeg = 32
	}
	out := make([]Vec2, 0, (len(points)-1)*samplesPerSeg+1)
	for i := 0; i < len(points)-1; i++ {
		p0 := points[0]
		if i > 0 {
			p0 = points[i-1]
		}
		p1 := points[i]
		p2 := points[i+1]
		p3 := points[len(points)-1]
		if i+2 < len(points) {
			p3 = points[i+2]
		}
		for s := 0; s < samplesPerSeg; s++ {
			t := float64(s) / float64(samplesPerSeg)
			t2 := t * t
			t3 := t2 * t
			x := 0.5 * ((2 * p1.X) + (-p0.X+p2.X)*t + (2*p0.X-5*p1.X+4*p2.X-p3.X)*t2 + (-p0.X+3*p1.X-3*p2.X+p3.X)*t3)
			y := 0.5 * ((2 * p1.Y) + (-p0.Y+p2.Y)*t + (2*p0.Y-5*p1.Y+4*p2.Y-p3.Y)*t2 + (-p0.Y+3*p1.Y-3*p2.Y+p3.Y)*t3)
			out = append(out, ClampVec(x, y, width, height))
		}
	}
	last := points[len(points)-1]
	out = append(out, ClampVec(last.X, last.Y, width, height))
	return out
}

func ComputeMoveTrajectory(start, end Vec2, curve *int, human bool, width, height int, steps int, rng *rand.Rand) []Vec2 {
	if rng == nil {
		rng = rand.New(rand.NewSource(time.Now().UnixNano()))
	}
	if steps < 2 {
		steps = 2
	}
	dx := end.X - start.X
	dy := end.Y - start.Y
	dist := math.Hypot(dx, dy)
	if dist < 1 {
		return []Vec2{ClampVec(end.X, end.Y, width, height)}
	}
	curveOffset := 0.0
	if curve != nil {
		curveOffset = float64(*curve)
	} else if human && dist >= 10 {
		sign := 1.0
		if rng.Intn(2) == 0 {
			sign = -1.0
		}
		mag := Clamp(dist*(0.05+rng.Float64()*0.07), 8, 65)
		curveOffset = sign * mag
	}

	var out []Vec2
	if math.Abs(curveOffset) < 0.5 {
		out = make([]Vec2, 0, steps+4)
		for i := 0; i <= steps; i++ {
			t := float64(i) / float64(steps)
			if human {
				t = EaseInOutCubic(t)
			}
			out = append(out, ClampVec(start.X+dx*t, start.Y+dy*t, width, height))
		}
	} else {
		perpX := -dy / dist
		perpY := dx / dist
		tMid := 0.5
		if human {
			tMid = 0.42 + rng.Float64()*0.16
		}
		ctrl := ClampVec(start.X+dx*tMid+perpX*curveOffset, start.Y+dy*tMid+perpY*curveOffset, width, height)
		out = SampleQuadraticBezier(start, ctrl, end, steps, width, height, human)
	}

	if human && len(out) > 2 {
		// Taper organic micro-tremor so start and target endpoints remain exact.
		n := len(out)
		for i := 1; i < n-1; i++ {
			envelope := math.Sin(math.Pi * float64(i) / float64(n-1))
			amp := 1.2 * envelope
			jx := (rng.Float64()*2 - 1) * amp
			jy := (rng.Float64()*2 - 1) * amp
			out[i] = ClampVec(out[i].X+jx, out[i].Y+jy, width, height)
		}
	}

	if human && dist >= 180 && steps >= 8 {
		ux := dx / dist
		uy := dy / dist
		perpX := -uy
		perpY := ux
		overMag := Clamp(dist*0.022+rng.Float64()*4.0, 4.0, 16.0)
		sideDrift := (rng.Float64()*2 - 1) * 3.0
		overshoot := ClampVec(end.X+ux*overMag+perpX*sideDrift, end.Y+uy*overMag+perpY*sideDrift, width, height)
		if math.Hypot(overshoot.X-out[len(out)-1].X, overshoot.Y-out[len(out)-1].Y) >= 1.0 {
			settleMid := ClampVec((overshoot.X+end.X)/2.0, (overshoot.Y+end.Y)/2.0, width, height)
			out = append(out, overshoot, settleMid, ClampVec(end.X, end.Y, width, height))
		}
	}
	return out
}

// ComputeMoveStepDurations returns per-segment durations across intervals summing
// to totalMs. When human is true, pacing follows a non-uniform ease-in-out
// acceleration and deceleration curve with subtle organic variance.
func ComputeMoveStepDurations(intervals, totalMs int, human bool, rng *rand.Rand) []time.Duration {
	if intervals <= 0 {
		return nil
	}
	out := make([]time.Duration, intervals)
	if totalMs <= 0 {
		return out
	}
	if !human {
		base := totalMs / intervals
		rem := totalMs % intervals
		for i := 0; i < intervals; i++ {
			ms := base
			if i < rem {
				ms++
			}
			out[i] = time.Duration(ms) * time.Millisecond
		}
		return out
	}
	if rng == nil {
		rng = rand.New(rand.NewSource(time.Now().UnixNano()))
	}
	weights := make([]float64, intervals)
	var sumW float64
	for i := 0; i < intervals; i++ {
		u := (float64(i) + 0.5) / float64(intervals)
		// Slower at acceleration start and target settle, brisker in mid-flight.
		bellSlow := 1.0 + 0.70*math.Pow(2.0*math.Abs(u-0.5), 1.4)
		jitter := 0.85 + 0.30*rng.Float64()
		w := bellSlow * jitter
		weights[i] = w
		sumW += w
	}
	return allocateWeightedDurations(weights, sumW, totalMs)
}

// ComputeScrollStepDurations returns per-tick sleep durations across scroll
// ticks. When human is true, delays increase smoothly along a wheel-inertia
// deceleration curve; if totalMs <= 0 while human is true, a realistic default
// total duration is chosen automatically.
func ComputeScrollStepDurations(intervals, totalMs int, human bool, rng *rand.Rand) []time.Duration {
	if intervals <= 0 {
		return nil
	}
	if rng == nil {
		rng = rand.New(rand.NewSource(time.Now().UnixNano()))
	}
	if totalMs <= 0 {
		if !human {
			return make([]time.Duration, intervals)
		}
		totalMs = max(intervals*18, HumanDuration(intervals*32, true, rng))
	}
	if !human {
		base := totalMs / intervals
		rem := totalMs % intervals
		out := make([]time.Duration, intervals)
		for i := 0; i < intervals; i++ {
			ms := base
			if i < rem {
				ms++
			}
			out[i] = time.Duration(ms) * time.Millisecond
		}
		return out
	}
	weights := make([]float64, intervals)
	var sumW float64
	for i := 0; i < intervals; i++ {
		u := float64(i) / float64(max(1, intervals-1))
		decel := 0.55 + 1.45*math.Pow(u, 1.35)
		jitter := 0.85 + 0.30*rng.Float64()
		w := decel * jitter
		weights[i] = w
		sumW += w
	}
	return allocateWeightedDurations(weights, sumW, totalMs)
}

func allocateWeightedDurations(weights []float64, sumW float64, totalMs int) []time.Duration {
	n := len(weights)
	msVals := make([]int, n)
	assigned := 0
	for i, w := range weights {
		v := int(math.Round((w / sumW) * float64(totalMs)))
		if totalMs >= n && v < 1 {
			v = 1
		}
		msVals[i] = v
		assigned += v
	}
	diff := totalMs - assigned
	if diff > 0 {
		for idx := 0; diff > 0; idx++ {
			msVals[idx%n]++
			diff--
		}
	} else if diff < 0 {
		// Trim surplus from largest entries first to keep timings positive.
		for diff < 0 {
			bestIdx := 0
			for i := 1; i < n; i++ {
				if msVals[i] > msVals[bestIdx] {
					bestIdx = i
				}
			}
			if msVals[bestIdx] == 0 {
				break
			}
			msVals[bestIdx]--
			diff++
		}
	}
	out := make([]time.Duration, n)
	for i, ms := range msVals {
		out[i] = time.Duration(ms) * time.Millisecond
	}
	return out
}

// ComputeTypeCharDelayMs computes realistic inter-keystroke delay in milliseconds.
func ComputeTypeCharDelayMs(baseDelayMs int, ch, nextCh rune, human bool, rng *rand.Rand) int {
	if !human {
		if baseDelayMs < 0 {
			return 0
		}
		return baseDelayMs
	}
	if rng == nil {
		rng = rand.New(rand.NewSource(time.Now().UnixNano()))
	}
	base := baseDelayMs
	if base <= 0 {
		base = 42
	}
	delay := float64(base) * (0.65 + rng.Float64()*0.75)
	if ch == nextCh && ch != ' ' && ch != '\t' && ch != '\n' {
		delay *= 0.72
	}
	switch ch {
	case ' ', '\t':
		delay += float64(18 + rng.Intn(46))
	case '.', ',', '!', '?', ';', ':', '\n':
		delay += float64(28 + rng.Intn(66))
	}
	if (nextCh >= 'A' && nextCh <= 'Z') || (nextCh >= '0' && nextCh <= '9') {
		delay += float64(8 + rng.Intn(22))
	}
	out := int(math.Round(delay))
	if out < 8 {
		out = 8
	}
	capMs := max(1200, base*3)
	if out > capMs {
		out = capMs
	}
	return out
}

func BuildWavHeader(pcmDataLen, sampleRate, channels, bitsPerSample int) []byte {
	byteRate := sampleRate * channels * bitsPerSample / 8
	blockAlign := channels * bitsPerSample / 8
	totalDataLen := pcmDataLen + 36
	h := make([]byte, 44)
	copy(h[0:4], "RIFF")
	binary.LittleEndian.PutUint32(h[4:8], uint32(totalDataLen))
	copy(h[8:12], "WAVE")
	copy(h[12:16], "fmt ")
	binary.LittleEndian.PutUint32(h[16:20], 16)
	binary.LittleEndian.PutUint16(h[20:22], 1)
	binary.LittleEndian.PutUint16(h[22:24], uint16(channels))
	binary.LittleEndian.PutUint32(h[24:28], uint32(sampleRate))
	binary.LittleEndian.PutUint32(h[28:32], uint32(byteRate))
	binary.LittleEndian.PutUint16(h[32:34], uint16(blockAlign))
	binary.LittleEndian.PutUint16(h[34:36], uint16(bitsPerSample))
	copy(h[36:40], "data")
	binary.LittleEndian.PutUint32(h[40:44], uint32(pcmDataLen))
	return h
}

func IsPcm16Silent(pcm []byte) bool {
	if len(pcm) < 2 {
		return true
	}
	for i := 0; i+1 < len(pcm); i += 2 {
		sample := int16(binary.LittleEndian.Uint16(pcm[i : i+2]))
		if sample > 16 || sample < -16 {
			return false
		}
	}
	return true
}
