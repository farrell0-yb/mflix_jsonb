'use client';

import { useEffect, useState } from 'react';
import styles from './DataTargetSelector.module.css';

type DataTarget = 'mongodb' | 'yugabytedb';

const STORAGE_KEY = 'mflix:data-target';
const DEFAULT_TARGET: DataTarget = 'mongodb';

const targets: Array<{ value: DataTarget; label: string }> = [
  { value: 'mongodb', label: 'MongoDB' },
  { value: 'yugabytedb', label: 'YugabyteDB' },
];

export default function DataTargetSelector() {
  const [selectedTarget, setSelectedTarget] = useState<DataTarget>(DEFAULT_TARGET);

  useEffect(() => {
    const storedTarget = window.localStorage.getItem(STORAGE_KEY);

    if (storedTarget === 'mongodb' || storedTarget === 'yugabytedb') {
      setSelectedTarget(storedTarget);
    }
  }, []);

  const handleChange = (target: DataTarget) => {
    setSelectedTarget(target);
    window.localStorage.setItem(STORAGE_KEY, target);
    window.dispatchEvent(new CustomEvent('mflix:data-target-change', { detail: { target } }));
  };

  return (
    <fieldset className={styles.selector} aria-label="Data target">
      {targets.map((target) => (
        <label
          key={target.value}
          className={`${styles.option} ${selectedTarget === target.value ? styles.selected : ''}`}
        >
          <input
            type="radio"
            name="data-target"
            value={target.value}
            checked={selectedTarget === target.value}
            onChange={() => handleChange(target.value)}
          />
          <span>{target.label}</span>
        </label>
      ))}
    </fieldset>
  );
}
