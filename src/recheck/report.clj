(ns recheck.report
  "Turns the raw data into the tables in results/tables.md.
  Run from the repository root: clojure -J-Xmx2g -M -m recheck.report"
  (:require [clojure.java.io :as io]
            [clojure.string :as str])
  (:import (java.util.zip GZIPInputStream)))

(def sizes [10 25 50 100 250 500 1000])
(def large [250 500 1000])
(def seeds (range 5))
(def density-with-paper-data 15)

(def cpu-slowdown
  "Assumed, not measured: how much slower the CPU in the paper is than ours."
  3)

;; ---------------------------------------------------------------------------
;; Reading. A run is a vector of [microseconds cost], one entry per improvement.

(defn read-rows [file]
  (with-open [r (io/reader (GZIPInputStream. (io/input-stream (io/file "data" file))))]
    (mapv #(str/split % #" ") (line-seq r))))

(defn runs
  "{[n density seed] {repetition run}} from rows `algo n density seed repetition us cost`.
  A repetition that recorded nothing has no rows and is added as an empty run."
  [rows densities repetitions]
  (let [found (reduce (fn [acc [_ n d i r us cost]]
                        (update-in acc [(mapv parse-long [n d i]) (parse-long r)]
                                   (fnil conj []) [(parse-double us) (parse-long cost)]))
                      {} rows)]
    (into {} (for [n sizes d densities i seeds
                   :let [cell (found [n d i])]]
               (do (when-not cell (throw (ex-info "no data for instance" {:instance [n d i]})))
                   (when-not (every? (set (range repetitions)) (keys cell))
                     (throw (ex-info "unexpected repetition" {:instance [n d i]})))
                   [[n d i] (into {} (for [r (range repetitions)] [r (get cell r [])]))])))))

(defn best-known
  "{[n density seed] [cost cost cost]} from three long runs per instance."
  [rows]
  (let [found (reduce (fn [acc [_ _ n d i _ _ cost]]
                        (update acc (mapv parse-long [n d i]) (fnil conj []) (parse-long cost)))
                      {} rows)]
    (doseq [n sizes d [5 15 30] i seeds]
      (when-not (= 3 (count (found [n d i])))
        (throw (ex-info "expected three long runs" {:instance [n d i] :found (found [n d i])}))))
    found))

(defn dwave-runs
  "{version {[n limit-ms] [{:seed :cost :wall}]}}"
  [rows]
  (let [by-version (group-by first rows)]
    (doseq [[v rs] by-version]
      (when-not (= (* 7 5 4 5) (count rs))
        (throw (ex-info "incomplete D-Wave data" {:version v :rows (count rs)}))))
    (update-vals by-version
                 (fn [rs] (group-by :cell (for [[_ n _ i limit _ cost wall] rs]
                                            {:cell [(parse-long n) (parse-long limit)]
                                             :seed (parse-long i) :cost (parse-long cost)
                                             :wall (parse-double wall)}))))))

(defn paper-values
  "{[quantity solver limit-ms n] value}, limit-ms is nil for power."
  []
  (into {} (for [line (rest (str/split-lines (slurp "results/paper.csv")))
                 :let [[quantity solver limit n v] (str/split line #",")]]
             [[quantity solver (parse-long limit) (parse-long n)] (parse-double v)])))

;; ---------------------------------------------------------------------------
;; Evaluation

(defn mean [xs] (/ (reduce + xs) (double (count xs))))
(defn median [xs] (nth (sort xs) (quot (count xs) 2)))

(defn cost-at [run us]
  (reduce (fn [best [t cost]] (if (<= t us) (min best cost) best)) 0 run))

(defn gap
  "Percent gap as in the paper (equation 24): costs above 0 count as 0."
  [reference cost]
  (* 100.0 (- 1.0 (/ (min cost 0) (double reference)))))

(defn instance-gap [series refs instance us]
  (mean (map #(gap (refs instance) (cost-at % us)) (vals (series instance)))))

(defn mean-gap [series refs n d us]
  (mean (map #(instance-gap series refs [n d %] us) seeds)))

(defn empty-runs [series n d us]
  (count (for [i seeds run (vals (series [n d i])) :when (zero? (cost-at run us))] run)))

(defn time-to-gap
  "First time in us at which the mean gap is at most `target`, nil if never."
  [series refs n d target]
  (->> (for [i seeds run (vals (series [n d i])) [t] run] t)
       distinct sort
       (filter #(<= (mean-gap series refs n d %) target))
       first))

(defn dwave-gap [cells refs n limit]
  (mean (map #(gap (refs [n density-with-paper-data (:seed %)]) (:cost %)) (cells [n limit]))))

;; ---------------------------------------------------------------------------
;; Output

(defn fmt [digits x] (if x (format (str "%." digits "f") (double x)) "never"))
(def f1 (partial fmt 1))
(def f2 (partial fmt 2))

(defn span [digits xs]
  (if (every? some? xs)
    (str/join " to " (distinct (map #(fmt digits (apply % xs)) [min max])))
    "not always reached"))

(defn table [title note header rows]
  (println (str "\n## " title "\n"))
  (when note (println (str note "\n")))
  (println (str "| " (str/join " | " header) " |"))
  (println (str "|" (str/join (repeat (count header) "---|"))))
  (doseq [row rows] (println (str "| " (str/join " | " row) " |"))))

(defn optional [file f] (when (.exists (io/file "data" file)) (f (read-rows file))))

(defn load-data []
  (let [all [5 15 30]
        random-rows (group-by first (read-rows "random-fast.txt.gz"))
        long-runs (best-known (read-rows "bks.txt.gz"))
        reference (into {} (for [[_ n d i _ _ cost] (read-rows "reference600.txt.gz")]
                             [(mapv parse-long [n d i]) (parse-long cost)]))]
    (when-not (= 5 (count random-rows)) (throw (ex-info "expected five random-start repeats" {})))
    (when-not (= 10 (count reference)) (throw (ex-info "expected ten 600 s runs" {})))
    {:paper (paper-values)
     :long-runs long-runs
     :best (update-vals long-runs #(apply min %))
     :reference reference
     :dwave (dwave-runs (read-rows "dwave.txt.gz"))
     :zero (runs (read-rows "zero-fast.txt.gz") all 20)
     :zero-long (runs (read-rows "zero-long.txt.gz") [15] 5)
     :greedy (runs (read-rows "greedy-fast.txt.gz") all 20)
     :random (vec (for [[_ rows] (sort-by (comp parse-long key) random-rows)]
                    (runs (map rest rows) [15] 20)))
     :zero-slow (optional "zero-slow.txt.gz" #(runs % all 20))
     :random-slow (optional "random-slow.txt.gz" #(runs % [15] 20))}))

(defn quality-tables [{:keys [paper best dwave zero zero-long zero-slow random greedy]}]
  (let [d density-with-paper-data
        versions (sort (keys dwave))]
    (table "Solution quality"
           "Mean gap to the best known solution in percent, 15 % edge density, lower is better. Loihi 2 and the first tabu column are read from figure 2 of the paper and are relative to the paper's own reference solutions. Random start: range over five repeats of 100 runs each."
           (concat ["limit" "variables" "Loihi 2 (paper)" "D-Wave tabu (paper)"]
                   (map #(str "D-Wave tabu " % " (here)") versions)
                   ["own tabu, x = 0" "own tabu, random start" "own tabu, x = 0, efficiency core" "greedy with graph knowledge"])
           (for [ms [1 10 100] n sizes :let [us (* 1000.0 ms)]]
             (concat [(str ms " ms") n (f1 (paper ["gap" "loihi" ms n])) (f1 (paper ["gap" "tabu" ms n]))]
                     (map #(f1 (dwave-gap (dwave %) best n ms)) versions)
                     [(f1 (mean-gap zero best n d us))
                      (span 1 (map #(mean-gap % best n d us) random))
                      (if zero-slow (f1 (mean-gap zero-slow best n d us)) "-")
                      (f1 (mean-gap greedy best n d us))])))
    (table "Solution quality at 1 s" nil
           (concat ["variables" "Loihi 2 (paper)" "D-Wave tabu (paper)"]
                   (map #(str "D-Wave tabu " % " (here)") versions) ["own tabu, x = 0"])
           (for [n sizes]
             (concat [n (f1 (paper ["gap" "loihi" 1000 n])) (f1 (paper ["gap" "tabu" 1000 n]))]
                     (map #(f1 (dwave-gap (dwave %) best n 1000)) versions)
                     [(f1 (mean-gap zero-long best n d 1e6))])))
    (table "Other densities, own tabu from x = 0"
           "The paper shows Loihi 2 solution quality only for 15 %, so there is nothing to compare with."
           ["density" "variables" "0.1 ms" "1 ms" "10 ms" "100 ms"]
           (for [d [5 30] n large]
             (into [(str d " %") n] (map #(f1 (mean-gap zero best n d %)) [1e2 1e3 1e4 1e5]))))))

(defn per-instance-table [{:keys [paper best zero random]}]
  (table "Per instance"
         "Mean gap in percent for graph seeds 0 to 4. For the random start all five repeats are pooled (100 runs per instance). \"Empty\" counts runs that had not reached any solution better than the all-zero one; they enter the mean as 100 %. The paper publishes only the mean over instances."
         ["time" "variables" "Loihi 2 mean (paper)" "x = 0, per instance" "x = 0, empty" "random, per instance" "random, empty"]
         (for [[label us ms] [["1/3 ms" (/ 1e3 3) 1] ["1 ms" 1e3 1] ["10 ms" 1e4 10]] n large
               :let [d density-with-paper-data
                     each (fn [f] (str/join " / " (map #(f1 (f [n d %])) seeds)))]]
           [label n (f1 (paper ["gap" "loihi" ms n]))
            (each #(instance-gap zero best % us))
            (str (empty-runs zero n d us) " of 100")
            (each (fn [k] (mean (map #(instance-gap % best k us) random))))
            (str (reduce + (map #(empty-runs % n d us) random)) " of 500")])))

(defn crossing-times
  "Times in us to reach the Loihi 2 mean gap: x = 0, five random repeats, and
  both on the slow core (nil if not measured)."
  [{:keys [paper best zero random zero-slow random-slow]} ms n]
  (let [t #(time-to-gap % best n density-with-paper-data (paper ["gap" "loihi" ms n]))]
    {:zero (t zero) :random (mapv t random)
     :zero-slow (some-> zero-slow t) :random-slow (some-> random-slow t)}))

(defn break-even-tables [{:keys [paper] :as data}]
  (let [cells (for [ms [1 10] n large] [ms n (crossing-times data ms n)])
        measured (fn [f x] (if x (f x) "-"))]
    (table "Time to reach Loihi 2 quality"
           "Microseconds until the mean gap is at or below the value Loihi 2 has at the limit."
           ["limit" "variables" "gap to reach" "x = 0" "random start" "x = 0, efficiency core" "random start, efficiency core"]
           (for [[ms n t] cells]
             [(str ms " ms") n (f1 (paper ["gap" "loihi" ms n])) (f1 (:zero t)) (span 0 (:random t))
              (measured f1 (:zero-slow t)) (measured (partial fmt 0) (:random-slow t))]))
    (table "Break-even slowdown"
           "How many times slower the CPU could be before Loihi 2 draws level: the limit divided by the time above."
           ["limit" "variables" "x = 0" "random start" "x = 0, efficiency core" "random start, efficiency core"]
           (for [[ms n t] cells :let [factor #(when % (/ (* 1000.0 ms) %))]]
             [(str ms " ms") n (fmt 0 (factor (:zero t))) (span 1 (map factor (:random t)))
              (measured (partial fmt 0) (factor (:zero-slow t))) (measured f1 (factor (:random-slow t)))]))
    (table "Energy to equal quality (calculated, not measured)"
           (str "CPU energy divided by Loihi 2 energy; below 1 the CPU needs less. CPU: time to reach the Loihi 2 quality, times "
                cpu-slowdown " (assumed slowdown), times the paper's tabu power for that size. Loihi 2: limit times the paper's power for that size. All CPU values scale linearly with the assumed slowdown. The paper reports a different quantity: the power ratio at equal run time (37x on average).")
           ["limit" "variables" "Loihi 2 power (W)" "CPU power (W)" "x = 0" "random start" "x = 0, efficiency core" "random start, efficiency core"]
           (for [[ms n t] cells
                 :let [loihi (paper ["power" "loihi" nil n]) cpu (paper ["power" "tabu" nil n])
                       ratio #(when % (/ (* cpu-slowdown % cpu) (* 1000.0 ms loihi)))]]
             [(str ms " ms") n (f2 loihi) (f1 cpu) (f2 (ratio (:zero t))) (span 2 (map ratio (:random t)))
              (measured f2 (ratio (:zero-slow t))) (measured f2 (ratio (:random-slow t)))]))))

(defn reference-tables [{:keys [paper best dwave reference long-runs]}]
  (let [d density-with-paper-data
        old (dwave "1.1.0")
        mean-over (fn [m n] (mean (map #(m [n d %]) seeds)))]
    (table "Reference solutions as in the paper"
           "For 500 and 1000 variables the paper takes its best known solutions from D-Wave tabu with a 600 s limit. We repeated that with version 1.1.0, one run per instance, and compare our D-Wave gaps against it with the published ones."
           ["variables" "600 s reference, mean nodes" "best known here, mean nodes" "reference weaker by"
            "10 ms: here / paper" "100 ms: here / paper" "1 s: here / paper"]
           (for [n [500 1000]]
             (into [n (f1 (- (mean-over reference n))) (f1 (- (mean-over best n)))
                    (str (f1 (* 100 (- 1 (/ (mean-over reference n) (mean-over best n))))) " %")]
                   (for [ms [10 100 1000]]
                     (str (f1 (dwave-gap old reference n ms)) " / " (f1 (paper ["gap" "tabu" ms n])))))))
    (table "Loihi 2 against the stronger reference (estimate)"
           "The paper's gaps converted to our best known solutions, assuming its reference is as good as our 600 s runs. The paper does not publish its reference values."
           ["variables" "1 ms: published" "1 ms: estimate" "10 ms: published" "10 ms: estimate"]
           (for [n [500 1000] :let [ratio (/ (mean-over reference n) (mean-over best n))]]
             (into [n] (mapcat (fn [ms] (let [g (paper ["gap" "loihi" ms n])]
                                          [(f1 g) (f1 (- 100 (* ratio (- 100 g))))]))
                               [1 10]))))
    (println (str "\nThree long runs agree on the best known cost for "
                  (count (filter #(apply = %) (vals long-runs))) " of " (count long-runs) " instances."))))

(defn dwave-table [{:keys [dwave]}]
  (table "What a D-Wave call really does"
         "Median wall time of the whole call in ms, including problem set-up in Python and C++. \"No solution\": runs that returned a cost of 0 or above."
         ["version" "variables" "limit 1 ms" "limit 10 ms" "limit 100 ms" "no solution at 1 ms" "no solution at 10 ms"]
         (for [[v cells] (sort dwave) n large]
           (concat [v n]
                   (map #(f1 (median (map :wall (cells [n %])))) [1 10 100])
                   (map #(str (count (filter (comp nat-int? :cost) (cells [n %]))) " of 25") [1 10])))))

(defn tuning-table [_]
  (let [rows (read-rows "tune.txt.gz")
        found (reduce (fn [acc [t s _ n d i r us cost]]
                        (update-in acc [(mapv parse-long [t s]) [n d i r]]
                                   (fnil conj []) [(parse-double us) (parse-long cost)]))
                      {} rows)
        score (fn [cells us] (- (mean (map #(cost-at % us) (vals cells)))))]
    (doseq [[k cells] found]
      (when-not (= 135 (count cells)) (throw (ex-info "incomplete tuning data" {:setting k :runs (count cells)}))))
    (table "Tuning"
           "Mean solution size on graph seeds 5 to 9 (250, 500, 1000 variables, all densities, three runs each), higher is better. The ten best settings at 1 ms. Used everywhere: tenure 2, restart after 1000000 steps, the best setting at 300 ms and within noise of the best at 1 and 10 ms."
           ["tenure" "restart after" "1 ms" "10 ms" "300 ms"]
           (for [[[t s] cells] (take 10 (sort-by #(- (score (val %) 1e3)) found))]
             [t s (f2 (score cells 1e3)) (f2 (score cells 1e4)) (f2 (score cells 3e5))]))))

(defn criterion-table [{:keys [paper best dwave zero random] :as data}]
  (let [d density-with-paper-data
        loihi #(paper ["gap" "loihi" %1 %2])
        cells (for [ms [1 10] n large] [ms n])
        better? (fn [series share] (every? (fn [[ms n]] (<= (mean-gap series best n d (* share 1000 ms)) (loihi ms n))) cells))
        yes #(if % "yes" "no")
        cheaper? (fn [t n] (and t (<= (* cpu-slowdown t (paper ["power" "tabu" nil n]))
                                      (* 1000 (paper ["power" "loihi" nil n])))))]
    (table "The criterion"
           "Written down before the first run, but not independently timestamped. The random-start column was added later."
           ["question" "x = 0" "random start (five repeats)"]
           [["Validity check: does D-Wave tabu 1.1.0 fail at 1 ms for 500 and 1000 variables, as in the paper (100 % gap)?"
             (yes (every? #(> (dwave-gap (dwave "1.1.0") best % 1) 99) [500 1000])) "-"]
            ["Own solver at least as good as Loihi 2 at 1 and 10 ms for 250, 500, 1000 variables with a third of the time?"
             (yes (better? zero 1/3)) (str (count (filter #(better? % 1/3) random)) " of 5")]
            ["The same with the full time?" (yes (better? zero 1)) (str (count (filter #(better? % 1) random)) " of 5")]
            ["Less energy than Loihi 2 at 1 ms for all three sizes (calculated)?"
             (yes (every? #(cheaper? (:zero (crossing-times data 1 %)) %) large))
             (str (count (filter (fn [k] (every? #(cheaper? (nth (:random (crossing-times data 1 %)) k) %) large)) (range 5))) " of 5")]])))

(defn -main [& _]
  (let [data (load-data)]
    (println "# Result tables\n\nGenerated by `./run.sh report` from `data/` and `results/paper.csv`.")
    (doseq [f [criterion-table quality-tables per-instance-table break-even-tables
               reference-tables dwave-table tuning-table]]
      (f data))))
