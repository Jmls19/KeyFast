package br.com.rotafacil

/**
 * Agrupa paradas por proximidade viária, não apenas por distância em linha reta.
 *
 * A matriz vem do roteador de ruas e é dirigida: cada sentido pode ter custo
 * diferente ou não possuir ligação. Componentes conectados formam setores
 * operacionais que o otimizador tenta concluir antes de sair e retornar.
 */
internal object TerritorialCoveragePlanner {
    data class SectorResult(
        val sectorByStop: IntArray,
        val sectorCount: Int
    )

    fun buildSectors(
        stopCount: Int,
        roadDistancesMeters: Array<DoubleArray>,
        roadDurationsSeconds: Array<DoubleArray>,
        maxReachMeters: Double = 450.0,
        maxReachSeconds: Double = 8.0 * 60.0
    ): SectorResult {
        require(stopCount >= 0)
        require(roadDistancesMeters.size >= stopCount + 1)
        require(roadDurationsSeconds.size >= stopCount + 1)

        val parent = IntArray(stopCount) { it }

        fun root(value: Int): Int {
            var current = value
            while (parent[current] != current) {
                parent[current] = parent[parent[current]]
                current = parent[current]
            }
            return current
        }

        fun union(a: Int, b: Int) {
            val rootA = root(a)
            val rootB = root(b)
            if (rootA != rootB) parent[rootB] = rootA
        }

        for (a in 0 until stopCount) {
            for (b in a + 1 until stopCount) {
                // Matrix index zero is the journey origin; stops start at one.
                val forwardDistance = value(roadDistancesMeters, a + 1, b + 1)
                val reverseDistance = value(roadDistancesMeters, b + 1, a + 1)
                val forwardTime = value(roadDurationsSeconds, a + 1, b + 1)
                val reverseTime = value(roadDurationsSeconds, b + 1, a + 1)

                val connected = listOf(
                    forwardDistance to forwardTime,
                    reverseDistance to reverseTime
                ).any { (distance, seconds) ->
                    distance.isFinite() && seconds.isFinite() &&
                        distance in 0.0..maxReachMeters &&
                        seconds in 0.0..maxReachSeconds
                }
                if (connected) union(a, b)
            }
        }

        val ids = linkedMapOf<Int, Int>()
        val sectors = IntArray(stopCount) { index ->
            val representative = root(index)
            ids.getOrPut(representative) { ids.size }
        }
        return SectorResult(sectors, ids.size)
    }

    fun nearestReachableStop(
        roadDistancesMeters: DoubleArray,
        stopCount: Int
    ): Int? {
        return (0 until stopCount)
            .mapNotNull { index ->
                val distance = roadDistancesMeters.getOrNull(index + 1) ?: return@mapNotNull null
                if (distance.isFinite() && distance >= 0.0) index to distance else null
            }
            .minByOrNull { it.second }
            ?.first
    }

    private fun value(matrix: Array<DoubleArray>, row: Int, column: Int): Double {
        return matrix.getOrNull(row)?.getOrNull(column) ?: Double.NaN
    }
}
