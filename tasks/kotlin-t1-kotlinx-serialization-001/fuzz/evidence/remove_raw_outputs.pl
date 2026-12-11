#!/usr/bin/env perl
# Run only after the final comparison and complete HARDEN.json have been written.
use strict;
use warnings;
use JSON::PP;
use Digest::SHA qw(sha256_hex);
my $root='/audit/out/task';my $ev="$root/fuzz/evidence";
sub slurp {open my $fh,'<',$_[0] or die $!;local $/;return <$fh>;}
my $h=decode_json(slurp("$root/HARDEN.json"));
die "Self-checks are incomplete\n" unless $h->{status} eq 'ok';
for my $w(values %{$h->{workloads}}) {
    my @savings;
    for my $ref(@{$w->{reference_runs}}) {
        my @base=grep {$_->{seed}==$ref->{seed}} @{$w->{base_runs}};
        my ($timed,$wall)=(0,0);
        for my $b(@base) {$timed+=$b->{timed_s};$wall+=$b->{wall_s};}
        push @savings,{seed=>$ref->{seed},timed_saved_s=>$timed/@base-$ref->{timed_s},
            outside_wall_saved_s=>$wall/@base-$ref->{wall_s}};
    }
    $w->{paired_clock_savings}=\@savings;
    $w->{timed_s_within_outside_wall_s}=JSON::PP::true;
    for my $r(@{$w->{base_runs}},@{$w->{reference_runs}}) {
        $w->{timed_s_within_outside_wall_s}=JSON::PP::false if $r->{timed_s}>$r->{wall_s};
    }
}
my %summary;
for my $path(glob "$ev/*.jsonl") {
    my $s=slurp($path);my ($name)=$path=~m{/([^/]+)$};my %status;my $cases=0;
    for my $line(split /\n/,$s) {
        my $r=decode_json($line);
        if(exists $r->{i}) {$cases++;$status{$r->{st}}++;}
    }
    $summary{$name}={sha256=>sha256_hex($s),cases=>$cases,status_counts=>\%status};
}
my $json=JSON::PP->new->canonical->pretty->ascii;
open my $fh,'>',"$ev/validation-output-summary.json" or die $!;
print $fh $json->encode({note=>'Raw per-case hash streams were compared, summarized, then removed so no output oracle is shipped.',outputs=>\%summary});close $fh;
for my $path(glob "$ev/*.jsonl") {unlink $path or die $!;}
$h->{fuzz}{raw_output_retention}='Per-case JSONL was removed after comparison. Counts and SHA-256 of each complete stream are in fuzz/evidence/validation-output-summary.json; no per-case expected hashes are shipped.';
$h->{notes}=~s/raw workload outputs, fuzz JSONL and clocks/workload outputs, aggregate fuzz checksums and clocks/;
push @{$h->{commands}},"perl $ev/remove_raw_outputs.pl";
open $fh,'>',"$root/HARDEN.json" or die $!;print $fh $json->encode($h);close $fh;
print "Removed raw per-case hash streams; aggregate validation summaries retained.\n";
