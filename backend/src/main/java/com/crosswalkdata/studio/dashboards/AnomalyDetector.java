/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Finds unusual latest values in time series (CWBA-158), with no hand-set thresholds: a robust seasonal baseline.
 *
 * <p>For each series the latest period is compared with what was expected for it:</p>
 * <ul>
 *   <li>expected: the median of the same period in earlier seasons (the same week a year ago, two years ago...) when
 *   there are at least {@link Settings#minSeasons} of them, else the median of the last {@link Settings#recent}
 *   periods;</li>
 *   <li>spread: the median absolute deviation (MAD) of the same kind of residual over the history (each earlier
 *   value against the same period in the seasons before it, or against the periods just before it), so one earlier
 *   spike doesn't hide the next;</li>
 *   <li>score: the robust z, {@code 0.6745 * (value - expected) / MAD}. The latest value is unusual when |z| reaches
 *   the sensitivity's threshold, in the direction asked for. With a MAD of 0 (a flat history) it is unusual only when
 *   it differs from the expected value by at least {@link Settings#flatChange} (a fraction).</li>
 * </ul>
 * A series with fewer than {@link Settings#minHistory} earlier values is skipped: there is no baseline yet.
 */
final class AnomalyDetector {
  static final double MAD_SCALE = 0.6745;

  /** Thresholds and minimum history; settings.xml can change them (alert-*). */
  static final class Settings {
    final double low;
    final double medium;
    final double high;
    final int minHistory;
    final int recent;
    final int minSeasons;
    final double flatChange;

    Settings( double low, double medium, double high, int minHistory, int recent, int minSeasons, double flatChange ) {
      this.low = low;
      this.medium = medium;
      this.high = high;
      this.minHistory = minHistory;
      this.recent = recent;
      this.minSeasons = minSeasons;
      this.flatChange = flatChange;
    }

    static final Settings DEFAULTS = new Settings( 5.0, 3.5, 2.5, 8, 12, 3, 0.5 );

    double threshold( String sensitivity ) {
      switch ( sensitivity == null ? "medium" : sensitivity ) {
        case "low":
          return low;
        case "high":
          return high;
        default:
          return medium;
      }
    }
  }

  /** An unusual latest value. */
  static final class Flag {
    final String series;
    final String period;
    final double value;
    final double expected;
    final double z;

    Flag( String series, String period, double value, double expected, double z ) {
      this.series = series;
      this.period = period;
      this.value = value;
      this.expected = expected;
      this.z = z;
    }

    boolean up() {
      return value > expected;
    }
  }

  /** One series: its values in period order (null where there is none), and the periods' names. */
  static final class Series {
    final String name;
    final List<String> periods;
    final List<Double> values;

    Series( String name, List<String> periods, List<Double> values ) {
      this.name = name;
      this.periods = periods;
      this.values = values;
    }
  }

  private AnomalyDetector() {
  }

  /**
   * The series whose latest value is unusual.
   *
   * @param season    periods in a season (52 weeks, 12 months, 4 quarters, 7 days), 0 when there is none
   * @param direction up, down or both
   */
  static List<Flag> detect( List<Series> all, int season, String sensitivity, String direction, Settings s ) {
    double threshold = s.threshold( sensitivity );
    List<Flag> out = new ArrayList<>();
    for ( Series one : all ) {
      Flag f = latest( one, season, threshold, s );
      if ( f == null ) {
        continue;
      }
      boolean wanted = "up".equals( direction ) ? f.up() : "down".equals( direction ) ? !f.up() : true;
      if ( wanted ) {
        out.add( f );
      }
    }
    // the most unusual first
    out.sort( ( a, b ) -> Double.compare( Math.abs( b.z ), Math.abs( a.z ) ) );
    return out;
  }

  /** The latest value's flag, or null when it is usual or there is no baseline. */
  static Flag latest( Series one, int season, double threshold, Settings s ) {
    int n = one.values.size();
    if ( n == 0 || one.values.get( n - 1 ) == null ) {
      return null;
    }
    int earlier = 0;
    for ( int i = 0; i < n - 1; i++ ) {
      earlier += one.values.get( i ) == null ? 0 : 1;
    }
    if ( earlier < s.minHistory ) {
      return null;
    }
    double value = one.values.get( n - 1 );
    // one way of judging for the latest value and its history: by season when the latest has enough earlier
    // seasons, else by the recent periods
    boolean seasonal = season > 1 && sameSeason( one.values, n - 1, season ).size() >= s.minSeasons;
    Double expected = seasonal ? Double.valueOf( median( sameSeason( one.values, n - 1, season ) ) ) : recent( one.values, n - 1, s );
    if ( expected == null ) {
      return null;
    }
    // the spread of the history's own residuals, each against what was expected for it from what came before
    List<Double> residuals = new ArrayList<>();
    for ( int i = 0; i < n - 1; i++ ) {
      Double v = one.values.get( i );
      if ( v == null ) {
        continue;
      }
      List<Double> same = seasonal ? sameSeason( one.values, i, season ) : null;
      Double e = seasonal ? ( same.isEmpty() ? null : Double.valueOf( median( same ) ) ) : recent( one.values, i, s );
      if ( e != null ) {
        residuals.add( v - e );
      }
    }
    double centre = median( residuals );
    double mad = residuals.isEmpty() ? 0 : median( residuals.stream().map( r -> Math.abs( r - centre ) ).toList() );
    double diff = value - expected;
    if ( mad == 0 ) {
      double base = Math.abs( expected );
      boolean unusual = base == 0 ? diff != 0 : Math.abs( diff ) / base >= s.flatChange;
      return unusual ? new Flag( one.name, one.periods.get( n - 1 ), value, expected, diff > 0 ? Double.POSITIVE_INFINITY : Double.NEGATIVE_INFINITY ) : null;
    }
    double z = MAD_SCALE * diff / mad;
    return Math.abs( z ) >= threshold ? new Flag( one.name, one.periods.get( n - 1 ), value, expected, z ) : null;
  }

  /** The values at the same position in earlier seasons, the latest first. */
  static List<Double> sameSeason( List<Double> values, int at, int season ) {
    List<Double> same = new ArrayList<>();
    for ( int i = at - season; i >= 0; i -= season ) {
      if ( values.get( i ) != null ) {
        same.add( values.get( i ) );
      }
    }
    return same;
  }

  /** The median of the recent periods before {@code at}, or null when too few came before. */
  static Double recent( List<Double> values, int at, Settings s ) {
    List<Double> recent = new ArrayList<>();
    for ( int i = at - 1; i >= 0 && recent.size() < s.recent; i-- ) {
      if ( values.get( i ) != null ) {
        recent.add( values.get( i ) );
      }
    }
    return recent.size() < Math.min( s.recent, Math.max( 3, s.minHistory / 2 ) ) ? null : median( recent );
  }

  static double median( List<Double> xs ) {
    double[] a = xs.stream().mapToDouble( Double::doubleValue ).toArray();
    Arrays.sort( a );
    int m = a.length / 2;
    return a.length == 0 ? 0 : a.length % 2 == 1 ? a[m] : ( a[m - 1] + a[m] ) / 2;
  }

  /** Periods in a season for a Mondrian time level type; 0 when it has none. */
  static int season( String levelType ) {
    Map<String, Integer> by = new LinkedHashMap<>();
    by.put( "TimeWeeks", 52 );
    by.put( "TimeMonths", 12 );
    by.put( "TimeQuarters", 4 );
    by.put( "TimeDays", 7 );
    return by.getOrDefault( levelType == null ? "" : levelType, 0 );
  }
}
