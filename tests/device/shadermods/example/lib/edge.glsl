float edge(vec2 at) {
    return 1.0 - dot(at - 0.5, at - 0.5);
}
