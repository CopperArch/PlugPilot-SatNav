#!/usr/bin/env python3
"""Prints unit test results from the last run."""
import glob, os, xml.etree.ElementTree as E
for f in glob.glob(os.path.dirname(os.path.abspath(__file__)) + '/../app/build/test-results/*/*.xml'):
    r = E.parse(f).getroot(); print(r.get('name'), {k: r.get(k) for k in ('tests', 'failures', 'errors', 'time', 'timestamp')})
    for t in r.iter('testcase'):
        if t.find('failure') is not None: print('FAIL', t.get('name'), t.find('failure').get('message'))
    print(r.findtext('system-out').strip())
